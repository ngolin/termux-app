package io.termax.debian;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The calling Android user's shared storage namespace. Never expose /data or /mnt. */
public final class SharedStorage {
    private SharedStorage() {}

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    public static boolean granted() {
        return supported() && Environment.isExternalStorageManager();
    }

    // Bind the app's live /storage view once. Android adds and removes the volume
    // mount points underneath it even while a shell or runit supervisor is running.
    static boolean bind(List<String> arguments) {
        if (!granted()) return false;
        Collections.addAll(arguments, "-b", "/storage:/storage!");
        File primary = Environment.getExternalStorageDirectory();
        if (!primary.isDirectory()) return false;
        Collections.addAll(arguments, "-b", primary.getAbsolutePath() + ":/sdcard!");
        return true;
    }

    public static final class Volume {
        public final String name, path, uuid, state;
        public final boolean primary, removable, emulated, readable, writable;

        private Volume(Context context, StorageVolume volume, boolean granted) {
            name = volume.getDescription(context);
            uuid = volume.getUuid();
            primary = volume.isPrimary();
            removable = volume.isRemovable();
            emulated = volume.isEmulated();
            state = volume.getState();
            File directory = volume.getDirectory();
            path = directory == null ? null : directory.getAbsolutePath();
            boolean mounted = Environment.MEDIA_MOUNTED.equals(state);
            readable = granted && (mounted || Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))
                && directory != null && directory.isDirectory() && directory.canRead();
            writable = readable && mounted && directory.canWrite();
        }

        boolean matches(String requested) {
            return (primary && under(requested, "/sdcard")) || (path != null && under(requested, path));
        }

        private static boolean under(String requested, String root) {
            return requested.equals(root) || requested.startsWith(root + "/");
        }
    }

    public static List<Volume> volumes(Context context) {
        if (!supported()) return Collections.emptyList();
        boolean granted = granted();
        List<Volume> volumes = new ArrayList<>();
        for (StorageVolume volume : context.getSystemService(StorageManager.class).getStorageVolumes()) {
            volumes.add(new Volume(context, volume, granted));
        }
        return volumes;
    }

    public static void openSettings(Activity activity, int requestCode) {
        if (!supported()) throw new ActivityNotFoundException();
        try {
            activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", activity.getPackageName(), null)), requestCode);
        } catch (ActivityNotFoundException missing) {
            activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), requestCode);
        }
    }
}
