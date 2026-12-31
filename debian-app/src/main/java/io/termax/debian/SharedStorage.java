package io.termax.debian;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

/** Android's primary shared volume for the current Android user, never /data or all of /storage. */
public final class SharedStorage {
    private SharedStorage() {}

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    public static boolean granted() {
        return supported() && Environment.isExternalStorageManager();
    }

    @SuppressWarnings("deprecation") // PRoot needs the real filesystem path, not a content URI.
    public static String writablePath() {
        if (!granted() || !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) return null;
        return Environment.getExternalStorageDirectory().getAbsolutePath();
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
