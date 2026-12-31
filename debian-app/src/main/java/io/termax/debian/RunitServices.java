package io.termax.debian;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class RunitServices {
    static final String SERVICE_DIR = "/etc/debian-shell/service";
    private static final String MANAGED = "/usr/local/share/debian-shell/runit";
    private static final String BRIDGE = MANAGED + "/bridge";
    private static final int OUTPUT_LIMIT = 256 * 1024;

    private final DebianRootfs rootfs;
    private final File cache;

    private RunitServices(DebianRootfs rootfs, File cache) {
        this.rootfs = rootfs;
        this.cache = cache;
    }

    static synchronized RunitServices open(Context context) throws IOException, ErrnoException {
        DebianRootfs rootfs = DebianRootfs.prepare(context);
        Files.createDirectories(rootfs.path(SERVICE_DIR));
        Files.createDirectories(rootfs.path("/etc/debian-shell/sv"));
        install(context, rootfs.path(BRIDGE), "bridge", 0755);
        install(context, rootfs.path(MANAGED + "/ssh/run"), "ssh-run", 0755);
        install(context, rootfs.path(MANAGED + "/ssh/sshd_config"), "sshd_config", 0644);
        install(context, rootfs.path(MANAGED + "/cron/run"), "cron-run", 0755);
        for (String name : new String[]{"ssh", "cron"}) {
            install(context, rootfs.path(MANAGED + "/" + name + "/log/run"), "log-run", 0755);
        }
        return new RunitServices(rootfs, context.getCacheDir());
    }

    private static void install(Context context, Path path, String asset, int mode)
        throws IOException, ErrnoException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), ".asset-", null);
        try {
            try (InputStream input = context.getAssets().open("runit/" + asset)) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            if (Files.isRegularFile(path)
                && Arrays.equals(Files.readAllBytes(path), Files.readAllBytes(temporary))) {
                return;
            }
            Os.chmod(temporary.toString(), mode);
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    boolean installed() {
        return installedIn("/usr/bin/") || installedIn("/opt/debian-shell/runit/usr/bin/");
    }

    private boolean installedIn(String directory) {
        for (String name : new String[]{"runsvdir", "runsv", "sv", "svlogd"}) {
            if (!Files.isExecutable(rootfs.path(directory + name))) return false;
        }
        return true;
    }

    Process supervise() throws IOException {
        if (!installed()) throw new IOException("Install runit through Debian APT first.");
        // Clear Android's inherited signal state before starting the guest supervisor.
        return rootfs.process("/usr/bin/env", "--default-signal", "/bin/bash", BRIDGE, "supervise")
            .redirectErrorStream(true)
            .start();
    }

    List<Entry> list(boolean running) throws IOException, InterruptedException {
        List<Entry> services = new ArrayList<>();
        for (String line : invoke("list", running ? "running" : "stopped").split("\n")) {
            String[] fields = line.split("\t", 3);
            if (fields.length == 3) {
                services.add(new Entry(fields[0], fields[1].equals("1"), fields[2]));
            }
        }
        return services;
    }

    void control(String action, String name, boolean running) throws IOException, InterruptedException {
        invoke(action, name, running ? "running" : "stopped");
    }

    void stopAll() throws IOException, InterruptedException {
        invoke("stop-all");
    }

    String logs(String name) throws IOException, InterruptedException {
        return invoke("logs", name);
    }

    private String invoke(String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(BRIDGE);
        command.addAll(Arrays.asList(arguments));
        File output = File.createTempFile("runit-", ".out", cache);
        Process process = null;
        try {
            process = rootfs.process(command.toArray(new String[0]))
                .redirectErrorStream(true)
                .redirectOutput(output)
                .start();
            process.getOutputStream().close();
            if (!process.waitFor(10, TimeUnit.SECONDS)) throw new IOException("runit command timed out.");
            String result;
            try (RandomAccessFile stream = new RandomAccessFile(output, "r")) {
                int size = (int) Math.min(stream.length(), OUTPUT_LIMIT);
                byte[] bytes = new byte[size];
                stream.seek(stream.length() - size);
                stream.readFully(bytes);
                result = new String(bytes, StandardCharsets.UTF_8);
            }
            if (process.exitValue() != 0) {
                result = result.trim();
                throw new IOException(result.isEmpty() ? "runit command failed." : result);
            }
            return result;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(output.toPath());
        }
    }

    static final class Entry {
        final String name;
        final boolean enabled;
        final String status;

        Entry(String name, boolean enabled, String status) {
            this.name = name;
            this.enabled = enabled;
            this.status = status;
        }
    }
}
