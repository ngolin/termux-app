package io.termax.debian;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

import org.json.JSONObject;

import java.io.IOException;

public final class AndroidCliActivity extends Activity {
    private static final int CALLBACK = 1;

    private AndroidCli.Interaction interaction;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        interaction = AndroidCli.findInteraction(getIntent().getStringExtra("id"));
        if (interaction == null) {
            finish();
            return;
        }
        if (state == null) launch();
    }

    private void launch() {
        try {
            switch (interaction.operation) {
                case "storage":
                    SharedStorage.openSettings(this, CALLBACK);
                    break;
                case "permission":
                    requestPermissions(new String[]{interaction.permission}, CALLBACK);
                    break;
                case "result":
                    startActivityForResult(interaction.intent, CALLBACK);
                    break;
                case "start":
                    startActivity(interaction.intent);
                    complete(AndroidCli.response("submitted"));
                    break;
                default:
                    complete(AndroidCli.response("unsupported"));
            }
        } catch (ActivityNotFoundException missing) {
            complete(AndroidCli.response("no_handler"));
        } catch (SecurityException rejected) {
            complete(AndroidCli.response("denied", "message", "Android denied this operation."));
        } catch (IllegalArgumentException invalid) {
            complete(AndroidCli.response("invalid_request"));
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (interaction == null || requestCode != CALLBACK) return;
        boolean granted = results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED;
        complete(AndroidCli.response(granted ? "ok" : "denied", "permission", interaction.permission, "granted", granted));
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (interaction == null || requestCode != CALLBACK) return;
        if ("storage".equals(interaction.operation)) {
            // Settings does not report the switch state through resultCode.
            boolean granted = SharedStorage.granted();
            complete(AndroidCli.response(granted ? "ok" : "denied", "permission", interaction.permission,
                "granted", granted));
            return;
        }
        JSONObject description = AndroidCli.describe(data);
        if (resultCode == RESULT_OK && data != null && data.getData() != null
            && Intent.ACTION_OPEN_DOCUMENT.equals(interaction.intent.getAction())
            && "content".equals(data.getData().getScheme())
            && (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
            new Thread(() -> {
                JSONObject reply;
                try {
                    byte[] bytes = AndroidCli.captureDocument(this, data.getData());
                    reply = AndroidCli.response("ok", "kind", "activity_result", "result_code", resultCode,
                        "data", description, "document_id", AndroidCli.rememberDocument(bytes));
                } catch (IOException | SecurityException failure) {
                    reply = AndroidCli.response("document_unavailable", "kind", "activity_result",
                        "result_code", resultCode, "data", description,
                        "message", "The document is unreadable or exceeds 1 MiB.");
                }
                JSONObject result = reply;
                runOnUiThread(() -> complete(result));
            }, "android-cli-document").start();
        } else {
            complete(AndroidCli.response(resultCode == RESULT_CANCELED ? "cancelled" : "ok",
                "kind", "activity_result", "result_code", resultCode, "data", description));
        }
    }

    @Override protected void onDestroy() {
        if (interaction != null && !isChangingConfigurations()) {
            interaction.complete(AndroidCli.response("cancelled"));
        }
        super.onDestroy();
    }

    private void complete(JSONObject result) {
        interaction.complete(result);
        finish();
    }
}
