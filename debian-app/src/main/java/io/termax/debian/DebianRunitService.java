package io.termax.debian;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class DebianRunitService extends Service {
    private static final String TAG = "DebianRunit";
    private static final String CHANNEL = "debian-services";
    private static final String STOP = "io.termax.debian.STOP_SERVICES";
    private static final String ENABLED = "enabled";
    private static final int NOTIFICATION_ID = 1;
    private static final int LOG_LIMIT = 16384;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    enum State { STOPPED, STARTING, RUNNING, STOPPING, FAILED }

    private static final StringBuilder console = new StringBuilder();
    static volatile State state = State.STOPPED;
    static String error;

    private final Handler main = new Handler(Looper.getMainLooper());

    // Only the worker touches the bridge and the owned PRoot process.
    private RunitServices services;
    private Process supervisor;
    private boolean destroyed;
    private volatile int generation;

    static void resumeIfEnabled(Context context) {
        if ((state == State.STOPPED || state == State.FAILED)
            && context.getSharedPreferences(CHANNEL, MODE_PRIVATE).getBoolean(ENABLED, false)) {
            start(context);
        }
    }

    static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, DebianRunitService.class));
        } catch (IllegalStateException failure) {
            state = State.FAILED;
            error = failure.getMessage();
            Log.w(TAG, "Starting the foreground service", failure);
        }
    }

    static void stop(Context context) {
        if (state == State.STARTING || state == State.RUNNING) {
            context.startService(new Intent(context, DebianRunitService.class).setAction(STOP));
        } else if (state != State.STOPPING) {
            context.getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean(ENABLED, false).apply();
            state = State.STOPPED;
            error = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean stop = intent != null && STOP.equals(intent.getAction());
        getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean(ENABLED, !stop).apply();
        if (stop) {
            state = State.STOPPING;
            int request = ++generation;
            WORKER.execute(() -> {
                terminate(true);
                main.post(() -> {
                    if (destroyed || request != generation) return;
                    state = State.STOPPED;
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf(startId);
                });
            });
        } else {
            startForeground(NOTIFICATION_ID, notification());
            if (state == State.STARTING || state == State.RUNNING) return START_NOT_STICKY;
            state = State.STARTING;
            error = null;
            int request = ++generation;
            synchronized (console) {
                console.setLength(0);
            }
            WORKER.execute(() -> launch(request));
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
            CHANNEL, getString(R.string.services_title), NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, DebianServicesActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 0,
            new Intent(this, DebianRunitService.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_services_notification)
            .setContentTitle(getString(R.string.services_notification_title))
            .setContentText(getString(R.string.services_notification_body))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, getString(R.string.stop_supervisor), stop).build())
            .build();
    }

    private void launch(int request) {
        try {
            RunitServices bridge = RunitServices.open(this);
            if (request != generation) return;
            Process process = bridge.supervise();
            services = bridge;
            supervisor = process;
            main.post(() -> {
                if (!destroyed && request == generation) state = State.RUNNING;
            });
            new Thread(() -> collectOutput(process, request), "runit-output").start();
        } catch (Exception failure) {
            Log.e(TAG, "Starting runsvdir", failure);
            main.post(() -> failed(request, failure.getMessage()));
        }
    }

    private void collectOutput(Process process, int request) {
        try (Reader output = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[2048];
            for (int count; (count = output.read(buffer)) != -1; ) {
                synchronized (console) {
                    if (request != generation) continue;
                    console.append(buffer, 0, count);
                    if (console.length() > LOG_LIMIT) console.delete(0, console.length() - LOG_LIMIT);
                }
            }
            int exit = process.waitFor();
            main.post(() -> failed(request, getString(R.string.supervisor_exited, exit)));
        } catch (IOException failure) {
            main.post(() -> failed(request, failure.getMessage()));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }

    static String console() {
        synchronized (console) {
            return console.toString();
        }
    }

    private void failed(int request, String message) {
        if (destroyed || request != generation) return;
        error = message;
        state = State.FAILED;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void terminate(boolean graceful) {
        Process process = supervisor;
        supervisor = null;
        if (process == null || !process.isAlive()) return;
        try {
            if (graceful) {
                try {
                    services.stopAll();
                } catch (IOException failure) {
                    Log.w(TAG, "Stopping services before PRoot exits", failure);
                }
            }
            process.getOutputStream().close();
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (IOException failure) {
            Log.w(TAG, "Closing the runit supervisor input", failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        generation++;
        if (state != State.FAILED) state = State.STOPPED;
        WORKER.execute(() -> terminate(false));
        super.onDestroy();
    }
}
