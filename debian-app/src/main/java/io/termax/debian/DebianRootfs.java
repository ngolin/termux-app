package io.termax.debian;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class DebianRootfs {
    private static final String RELEASE = "debian-trixie";
    private static final String READY = ".installed";
    private final File root;
    private final File runtime;
    private final File nativeDirectory;
    private final File resolver;

    private DebianRootfs(File root, File runtime, File nativeDirectory, File resolver) {
        this.root = root;
        this.runtime = runtime;
        this.nativeDirectory = nativeDirectory;
        this.resolver = resolver;
    }

    static synchronized DebianRootfs prepare(Context context) throws IOException, ErrnoException {
        File files = context.getFilesDir().getCanonicalFile();
        File root = new File(files, RELEASE);
        if (!new File(root, READY).isFile()) {
            if (root.exists()) {
                throw new IOException("The Debian directory exists without its installation marker.");
            }
            File staging = new File(files, RELEASE + ".staging");
            removeTree(staging.toPath());
            Files.createDirectory(staging.toPath());
            unpack(context, staging);
            for (String required : new String[]{"usr/bin/bash", "usr/bin/env", "usr/bin/apt", "usr/lib/os-release"}) {
                if (!new File(staging, required).isFile()) {
                    throw new IOException("The Debian image is missing " + required);
                }
            }
            Files.createFile(new File(staging, READY).toPath());
            Os.rename(staging.getPath(), root.getPath());
        }

        File runtime = new File(context.getCacheDir(), "proot");
        Files.createDirectories(runtime.toPath());
        Files.createDirectories(new File(root, ".l2s").toPath());
        Files.createDirectories(new File(runtime, "shm").toPath());
        try {
            installAndroidCli(context, root.toPath());
        } catch (IOException | ErrnoException failure) {
            Log.w("DebianShell", "Android CLI unavailable", failure);
        }
        File nativeDirectory = new File(context.getApplicationInfo().nativeLibraryDir);
        for (String program : new String[]{"libproot.so", "libproot-loader.so"}) {
            if (!new File(nativeDirectory, program).canExecute()) {
                throw new IOException("The APK's ARM64 executable is unavailable: " + program);
            }
        }
        return new DebianRootfs(root, runtime, nativeDirectory, writeResolver(context, runtime));
    }

    private static void installAndroidCli(Context context, Path root) throws IOException, ErrnoException {
        Path script = root.resolve("usr/local/bin/android-cli");
        Files.createDirectories(script.getParent());
        try (InputStream asset = context.getAssets().open("android-cli")) {
            Path temporary = Files.createTempFile(script.getParent(), ".android-cli-", null);
            try {
                Files.copy(asset, temporary, StandardCopyOption.REPLACE_EXISTING);
                Os.chmod(temporary.toString(), 0755);
                Files.move(temporary, script, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        AndroidCli.start(context, root.resolve("run/debian-shell/android-cli.sock"));
    }

    TerminalSession openShell(TerminalSessionClient client) {
        List<String> arguments = command("/bin/bash", "--login", "-i");
        return new TerminalSession(arguments.get(0), root.getPath(), arguments.toArray(new String[0]),
            hostEnvironment(), 10_000, client);
    }

    Path path(String guestPath) {
        return root.toPath().resolve(guestPath.substring(1));
    }

    ProcessBuilder process(String... guestCommand) {
        ProcessBuilder builder = new ProcessBuilder(command(guestCommand));
        builder.directory(root);
        builder.environment().clear();
        for (String entry : hostEnvironment()) {
            int equals = entry.indexOf('=');
            builder.environment().put(entry.substring(0, equals), entry.substring(equals + 1));
        }
        return builder;
    }

    private List<String> command(String... guestCommand) {
        List<String> arguments = new ArrayList<>(Arrays.asList(
            new File(nativeDirectory, "libproot.so").getPath(),
            "--kill-on-exit", "--link2symlink", "-0", "-r", root.getPath(),
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", new File(runtime, "shm").getPath() + ":/dev/shm", "-w", "/root"
        ));
        if (resolver != null) {
            arguments.add("-b");
            arguments.add(resolver.getPath() + ":/etc/resolv.conf");
        }
        arguments.addAll(Arrays.asList(
            "/usr/bin/env", "-i", "HOME=/root", "USER=root", "LOGNAME=root", "SHELL=/bin/bash",
            "TERM=xterm-256color", "COLORTERM=truecolor", "LANG=C.UTF-8", "TMPDIR=/tmp",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "SVDIR=" + RunitServices.SERVICE_DIR
        ));
        arguments.addAll(Arrays.asList(guestCommand));
        return arguments;
    }

    private String[] hostEnvironment() {
        return new String[]{
            "PATH=/system/bin", "LD_LIBRARY_PATH=" + nativeDirectory.getPath(),
            "PROOT_LOADER=" + new File(nativeDirectory, "libproot-loader.so").getPath(),
            "PROOT_TMP_DIR=" + runtime.getPath(),
            "PROOT_L2S_DIR=" + new File(root, ".l2s").getPath()
        };
    }

    private static File writeResolver(Context context, File runtime) throws IOException {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        Network network = manager == null ? null : manager.getActiveNetwork();
        LinkProperties properties = network == null ? null : manager.getLinkProperties(network);
        if (properties == null || properties.getDnsServers().isEmpty()) {
            return null; // The Debian image contains a fallback resolv.conf.
        }
        StringBuilder config = new StringBuilder();
        for (InetAddress server : properties.getDnsServers()) {
            config.append("nameserver ").append(server.getHostAddress()).append('\n');
        }
        File resolver = new File(runtime, "resolv.conf");
        Files.write(resolver.toPath(), config.toString().getBytes(StandardCharsets.UTF_8));
        return resolver;
    }

    private static void unpack(Context context, File staging) throws IOException, ErrnoException {
        String metadata = null;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream asset = context.getAssets().open("debian.zip.xz", AssetManager.ACCESS_STREAMING);
             XZInputStream compressed = new XZInputStream(new BufferedInputStream(asset), 16 * 1024);
             ZipInputStream archive = new ZipInputStream(compressed)) {
            for (ZipEntry entry; (entry = archive.getNextEntry()) != null; ) {
                String name = entry.getName();
                if (name.equals("metadata.tsv") && metadata == null) {
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    copy(archive, output, buffer);
                    metadata = new String(output.toByteArray(), StandardCharsets.UTF_8);
                    continue;
                }
                if (!name.startsWith("root/") || metadata != null) {
                    throw new IOException("Unexpected entry in the Debian image: " + name);
                }
                String relative = name.substring(5, entry.isDirectory() ? name.length() - 1 : name.length());
                Path path = entryPath(staging, relative).toPath();
                if (entry.isDirectory()) {
                    Files.createDirectories(path);
                } else {
                    Files.createDirectories(path.getParent());
                    try (OutputStream output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                        copy(archive, output, buffer);
                    }
                }
            }
            // ZipInputStream stops at the central directory. Read the XZ trailer as well.
            while (compressed.read(buffer) != -1) { }
        }
        if (metadata == null) {
            throw new IOException("The Debian image is missing file metadata.");
        }
        // The archive has no symlinks until all regular files and permissions are in place.
        for (String line : metadata.split("\n")) {
            String[] fields = line.split("\t", -1);
            if (fields.length == 2) {
                File file = entryPath(staging, fields[1]);
                Os.chmod(file.getPath(), Integer.parseInt(fields[0], 8));
            } else if (fields.length != 3 || !fields[0].equals("link")) {
                throw new IOException("Invalid file metadata in the Debian image.");
            }
        }
        for (String line : metadata.split("\n")) {
            String[] fields = line.split("\t", -1);
            if (fields[0].equals("link")) {
                Os.symlink(fields[2], entryPath(staging, fields[1]).getPath());
            }
        }
    }

    private static File entryPath(File staging, String relative) throws IOException {
        for (String part : relative.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Invalid archive path: " + relative);
            }
        }
        File path = new File(staging, relative);
        // Protect the parent while allowing symlinks with guest-relative or guest-absolute targets.
        if (!path.getParentFile().equals(path.getParentFile().getCanonicalFile())) {
            throw new IOException("Archive path has a symlink parent: " + relative);
        }
        return path;
    }

    private static void copy(InputStream input, OutputStream output, byte[] buffer) throws IOException {
        for (int count; (count = input.read(buffer)) != -1; ) {
            output.write(buffer, 0, count);
        }
    }

    private static void removeTree(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
