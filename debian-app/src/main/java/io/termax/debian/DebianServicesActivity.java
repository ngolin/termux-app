package io.termax.debian;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DebianServicesActivity extends Activity {
    private static final String INSTALL_COMMAND = "apt update && apt install --no-install-recommends runit";
    private static final long REFRESH_INTERVAL = 5000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Button> rows = new LinkedHashMap<>();
    private final Runnable refresh = this::refresh;

    private LinearLayout list;
    private TextView summary;
    private TextView empty;
    private Button toggle;
    private Button copyInstall;
    private boolean active;
    private int pending;
    private boolean installed;

    // Only the worker uses this bridge.
    private RunitServices bridge;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets area = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(area.left, area.top, area.right, area.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button(R.string.services_back);
        back.setOnClickListener(view -> {
            startActivity(new Intent(this, DebianActivity.class));
            finish();
        });
        bar.addView(back);
        TextView title = new TextView(this);
        title.setText(R.string.services_title);
        title.setTextSize(22);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button reload = button(R.string.services_refresh);
        reload.setOnClickListener(view -> refresh());
        bar.addView(reload);
        content.addView(bar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setPadding(dp(16), dp(8), dp(16), dp(16));
        panel.setOrientation(LinearLayout.VERTICAL);
        summary = new TextView(this);
        summary.setText(R.string.preparing_debian);
        summary.setTextSize(16);
        summary.setTextIsSelectable(true);
        panel.addView(summary);

        toggle = button(R.string.start_supervisor);
        toggle.setEnabled(false);
        toggle.setOnClickListener(view -> toggleSupervisor());
        panel.addView(toggle);

        copyInstall = button(R.string.copy_runit_install);
        copyInstall.setVisibility(Button.GONE);
        copyInstall.setOnClickListener(view -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("runit", INSTALL_COMMAND));
            if (Build.VERSION.SDK_INT < 32) {
                Toast.makeText(this, R.string.services_command_copied, Toast.LENGTH_SHORT).show();
            }
        });
        panel.addView(copyInstall);

        empty = new TextView(this);
        empty.setVisibility(TextView.GONE);
        panel.addView(empty);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        panel.addView(list);
        scroll.addView(panel);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(content);
    }

    @Override
    protected void onStart() {
        super.onStart();
        active = true;
        refresh();
    }

    @Override
    protected void onStop() {
        active = false;
        main.removeCallbacks(refresh);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void toggleSupervisor() {
        DebianRunitService.State state = DebianRunitService.state;
        if (state == DebianRunitService.State.RUNNING || state == DebianRunitService.State.STARTING) {
            DebianRunitService.stop(this);
        } else if (installed && state != DebianRunitService.State.STOPPING) {
            DebianRunitService.start(this);
            if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("asked_for_notifications", false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("asked_for_notifications", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        }
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, 400);
    }

    private void refresh() {
        main.removeCallbacks(refresh);
        if (pending != 0) return;
        run(true, services -> {
            boolean available = services.installed();
            List<RunitServices.Entry> entries = services.list(isRunning());
            return () -> render(available, entries);
        });
    }

    private void render(boolean available, List<RunitServices.Entry> entries) {
        installed = available;
        DebianRunitService.State state = DebianRunitService.state;
        switch (state) {
            case STARTING: summary.setText(R.string.supervisor_starting); break;
            case RUNNING: summary.setText(R.string.supervisor_running); break;
            case STOPPING: summary.setText(R.string.supervisor_stopping); break;
            case FAILED: summary.setText(getString(R.string.supervisor_failed, DebianRunitService.error)); break;
            default: summary.setText(available ? R.string.supervisor_stopped : R.string.runit_not_installed);
        }
        boolean started = state == DebianRunitService.State.RUNNING || state == DebianRunitService.State.STARTING;
        toggle.setText(started ? R.string.stop_supervisor : R.string.start_supervisor);
        toggle.setEnabled(started || (available && state != DebianRunitService.State.STOPPING));
        copyInstall.setVisibility(available ? Button.GONE : Button.VISIBLE);

        empty.setText(R.string.services_empty);
        empty.setVisibility(entries.isEmpty() ? TextView.VISIBLE : TextView.GONE);
        List<String> names = new ArrayList<>();
        for (RunitServices.Entry entry : entries) names.add(entry.name);
        if (!names.equals(new ArrayList<>(rows.keySet()))) {
            rows.clear();
            list.removeAllViews();
            for (String name : names) {
                Button row = button(0);
                row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                row.setMinHeight(dp(56));
                rows.put(name, row);
                list.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        for (RunitServices.Entry entry : entries) {
            Button row = rows.get(entry.name);
            String detail;
            if (!entry.enabled) {
                detail = getString(R.string.service_disabled);
            } else if (entry.status.startsWith("run: ")) {
                detail = getString(R.string.service_running);
            } else if (!entry.status.isEmpty()) {
                detail = entry.status;
            } else {
                detail = getString(R.string.service_enabled);
            }
            row.setText(entry.name + "\n" + detail);
            row.setOnClickListener(view -> actions(entry));
        }
    }

    private void actions(RunitServices.Entry entry) {
        List<String> labels = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        option(labels, actions, entry.enabled ? R.string.service_disable : R.string.service_enable,
            entry.enabled ? "disable" : "enable");
        if (entry.enabled && DebianRunitService.state == DebianRunitService.State.RUNNING) {
            option(labels, actions, R.string.service_start, "start");
            option(labels, actions, R.string.service_stop, "stop");
            option(labels, actions, R.string.service_restart, "restart");
        }
        option(labels, actions, R.string.service_logs, "logs");
        new AlertDialog.Builder(this).setTitle(entry.name)
            .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                String action = actions.get(index);
                if (action.equals("logs")) {
                    run(false, services -> {
                        String log = services.logs(entry.name);
                        return () -> showLogs(entry.name, log);
                    });
                } else {
                    run(false, services -> {
                        services.control(action, entry.name, isRunning());
                        return this::refresh;
                    });
                }
            }).show();
    }

    private void option(List<String> labels, List<String> actions, int label, String action) {
        labels.add(getString(label));
        actions.add(action);
    }

    private void showLogs(String name, String log) {
        TextView output = new TextView(this);
        output.setPadding(dp(16), dp(12), dp(16), dp(12));
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        if (log.isEmpty()) {
            String console = DebianRunitService.console();
            log = console.isEmpty() ? getString(R.string.service_logs_empty)
                : getString(R.string.service_logs_console, console);
        }
        output.setText(log);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(output);
        new AlertDialog.Builder(this).setTitle(getString(R.string.service_logs_title, name))
            .setView(scroll).setPositiveButton(android.R.string.ok, null).show();
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    private static boolean isRunning() {
        return DebianRunitService.state == DebianRunitService.State.RUNNING;
    }

    private void run(boolean automatic, Operation operation) {
        if (!active) return;
        pending++;
        worker.execute(() -> {
            Runnable result;
            try {
                if (bridge == null) bridge = RunitServices.open(getApplicationContext());
                result = operation.run(bridge);
            } catch (Exception failure) {
                String message = failure.getMessage();
                result = () -> {
                    if (automatic) {
                        summary.setText(message);
                    } else {
                        new AlertDialog.Builder(this).setTitle(R.string.services_error).setMessage(message)
                            .setPositiveButton(android.R.string.ok, null).show();
                    }
                };
            }
            Runnable completion = result;
            main.post(() -> {
                pending--;
                if (!active) return;
                if (pending == 0) {
                    main.removeCallbacks(refresh);
                    main.postDelayed(refresh, REFRESH_INTERVAL);
                }
                completion.run();
            });
        });
    }

    private Button button(int text) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        if (text != 0) button.setText(text);
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private interface Operation {
        Runnable run(RunitServices services) throws Exception;
    }
}
