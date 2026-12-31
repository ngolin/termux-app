package io.termax.debian;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionGroupInfo;
import android.content.pm.PermissionInfo;
import android.database.Cursor;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.provider.Telephony;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

final class AndroidCli {
    private static final String TAG = "AndroidCli";
    private static final int REQUEST_LIMIT = 16 * 1024;
    private static final int DOCUMENT_LIMIT = 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
        4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
    private static final AtomicReference<Interaction> INTERACTION = new AtomicReference<>();
    private static final Map<String, byte[]> DOCUMENTS = new LinkedHashMap<>();

    private static boolean listening;
    private static Activity foreground;

    private static final List<String> EVENT_ACTIONS = Arrays.asList(
        Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_BATTERY_LOW, Intent.ACTION_BATTERY_OKAY,
        Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED);

    private final Context context;

    private AndroidCli(Context context) {
        this.context = context;
    }

    static synchronized void start(Context context, Path socketPath) throws IOException {
        if (listening) return;
        Files.createDirectories(socketPath.getParent());
        Files.deleteIfExists(socketPath);
        LocalSocket endpoint = new LocalSocket();
        try {
            endpoint.bind(new LocalSocketAddress(socketPath.toString(), LocalSocketAddress.Namespace.FILESYSTEM));
            LocalServerSocket listener = new LocalServerSocket(endpoint.getFileDescriptor());
            AndroidCli bridge = new AndroidCli(context.getApplicationContext());
            new Thread(() -> bridge.accept(listener, endpoint), "android-cli").start();
            listening = true;
        } catch (IOException failure) {
            endpoint.close();
            throw failure;
        }
    }

    static void foreground(Activity activity, boolean resumed) {
        if (resumed) foreground = activity;
        else if (foreground == activity) foreground = null;
    }

    private void accept(LocalServerSocket listener, LocalSocket endpoint) {
        try (LocalSocket bound = endpoint; LocalServerSocket server = listener) {
            while (true) {
                LocalSocket peer = server.accept();
                try {
                    WORKERS.execute(() -> serve(peer));
                } catch (RejectedExecutionException busy) {
                    peer.close();
                }
            }
        } catch (IOException failure) {
            Log.w(TAG, "CLI socket stopped", failure);
        } finally {
            synchronized (AndroidCli.class) {
                listening = false;
            }
        }
    }

    private void serve(LocalSocket peer) {
        try (LocalSocket connection = peer) {
            if (connection.getPeerCredentials().getUid() != android.os.Process.myUid()) return;
            connection.setSoTimeout(3000);
            byte[] request = read(connection.getInputStream(), REQUEST_LIMIT);
            String[] fields = new String(request, StandardCharsets.UTF_8).split("\u0000", -1);
            JSONObject reply;
            try {
                if (fields.length < 4 || !fields[0].equals("1") || !fields[fields.length - 1].isEmpty()) {
                    throw new IllegalArgumentException("Invalid request or protocol version.");
                }
                reply = dispatch(fields[1], fields[2], Arrays.asList(fields).subList(3, fields.length - 1));
            } catch (SecurityException denied) {
                reply = response("denied", "message", "Android denied this operation.");
            } catch (IllegalArgumentException | JSONException invalid) {
                reply = response("invalid_request", "message", invalid.getMessage());
            } catch (Exception failure) {
                reply = response("failed", "message", "Android could not complete this operation.");
                Log.w(TAG, "CLI operation failed", failure);
            }
            OutputStream output = connection.getOutputStream();
            String status = reply.optString("status");
            int code = status.equals("ok") || status.equals("submitted") ? 0 : 1;
            output.write((code + "\n" + reply + "\n").getBytes(StandardCharsets.UTF_8));
            output.flush();
        } catch (IOException failure) {
            Log.d(TAG, "CLI client disconnected", failure);
        }
    }

    // Requests reach this dispatcher after checking the app UID. An agent policy can
    // also check a verified agent identity here when the app has agent isolation.
    private JSONObject dispatch(String group, String verb, List<String> arguments) throws Exception {
        switch (group + " " + verb) {
            case "app info":
                if (arguments.size() > 1) throw new IllegalArgumentException("Use android-cli app info [PACKAGE].");
                return appInfo(arguments.isEmpty() ? context.getPackageName() : arguments.get(0));
            case "storage list":
                exact(arguments, 0);
                return storage(null);
            case "storage info":
                exact(arguments, 1);
                return storage(arguments.get(0));
            case "permission catalog":
                exact(arguments, 0);
                return permissionCatalog();
            case "permission list":
                exact(arguments, 0);
                return permissionList();
            case "permission settings":
                exact(arguments, 0);
                return interact(new Interaction("start", null, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.getPackageName(), null))), 60);
            case "permission check":
                exact(arguments, 1);
                return response("ok", "permission", permission(permissionName(arguments.get(0))));
            case "permission request": {
                if (arguments.isEmpty()) throw new IllegalArgumentException("Specify a permission.");
                String name = permissionName(arguments.get(0));
                Options options = new Options(arguments.subList(1, arguments.size()), "--timeout");
                JSONObject state = permission(name);
                if (state.optBoolean("granted")) return response("ok", "permission", state);
                if (!state.optBoolean("declared")) return response("not_declared", "permission", state);
                if (Manifest.permission.MANAGE_EXTERNAL_STORAGE.equals(name) && SharedStorage.supported()) {
                    return interact(new Interaction("storage", name, null), options.timeout());
                }
                if (!state.optBoolean("runtime")) return response("unsupported", "permission", state);
                return interact(new Interaction("permission", name, null), options.timeout());
            }
            case "battery status": {
                exact(arguments, 0);
                Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                return battery == null ? response("unavailable") : response("ok", "battery", describe(battery));
            }
            case "phone dial":
                exact(arguments, 1);
                return interact(new Interaction("start", null,
                    new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber(arguments.get(0)), null))), 60);
            case "sms compose": {
                if (arguments.size() < 1 || arguments.size() > 2) throw new IllegalArgumentException("Specify a recipient and optional message.");
                Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phoneNumber(arguments.get(0)), null));
                if (arguments.size() == 2) intent.putExtra("sms_body", arguments.get(1));
                return interact(new Interaction("start", null, intent), 60);
            }
            case "sms list": {
                Options options = new Options(arguments, "--limit");
                int limit = bounded(options.one("--limit", "10"), 1, 50);
                String permission = Manifest.permission.READ_SMS;
                if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    return response("permission_required", "permission", permission(permission));
                }
                return smsList(limit);
            }
            case "intent send":
                exact(arguments, 1);
                return sendIntent(parseIntentRequest(arguments.get(0)));
            case "intent start":
            case "intent broadcast": {
                boolean activity = verb.equals("start");
                Options options = new Options(arguments, "--action", "--data", "--mime", "--category",
                    "--component", "--package", "--extras", activity ? "--for-result" : "--ordered", "--timeout");
                String mode = activity
                    ? (options.has("--for-result") ? "activity_result" : "activity")
                    : (options.has("--ordered") ? "ordered_broadcast" : "broadcast");
                return sendIntent(new JSONObject()
                    .put("mode", mode)
                    .put("action", options.required("--action"))
                    .put("data", options.one("--data", null))
                    .put("mime", options.one("--mime", null))
                    .put("component", options.one("--component", null))
                    .put("package", options.one("--package", null))
                    .put("categories", new JSONArray(options.values("--category")))
                    .put("extras", new JSONObject(options.one("--extras", "{}")))
                    .put("timeout", options.timeout()));
            }
            case "intent listen": {
                Options options = new Options(arguments, "--action", "--timeout");
                String action = options.required("--action");
                if (!EVENT_ACTIONS.contains(action)) {
                    return response("unsupported", "actions", new JSONArray(EVENT_ACTIONS));
                }
                return listen(action, options.timeout());
            }
            case "document read":
                exact(arguments, 1);
                return readDocument(arguments.get(0));
            default:
                throw new IllegalArgumentException("Unknown command. Run android-cli --help.");
        }
    }

    private JSONObject appInfo(String name) {
        if (!name.matches("[A-Za-z][A-Za-z0-9_.]*") || name.contains("..") || name.endsWith(".")) {
            throw new IllegalArgumentException("Expected an Android package name.");
        }
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(name, 0);
            return response("ok", "package", info.packageName,
                "versionName", info.versionName == null ? JSONObject.NULL : info.versionName,
                "versionCode", info.getLongVersionCode(),
                "targetSdk", info.applicationInfo.targetSdkVersion);
        } catch (PackageManager.NameNotFoundException unavailable) {
            // Android deliberately gives the same result for missing and filtered packages.
            return response("not_found_or_not_visible", "package", name);
        }
    }

    private JSONObject permissionCatalog() throws JSONException {
        Map<String, PermissionInfo> result = new TreeMap<>();
        PackageManager packages = context.getPackageManager();
        addPermissions(packages, null, result);
        for (PermissionGroupInfo group : packages.getAllPermissionGroups(0)) {
            addPermissions(packages, group.name, result);
        }
        JSONArray rows = new JSONArray();
        List<String> declared = declaredPermissions();
        for (PermissionInfo info : result.values()) rows.put(permission(info.name, info, declared));
        return response("ok", "permissions", rows);
    }

    private static void addPermissions(PackageManager packages, String group, Map<String, PermissionInfo> result) {
        try {
            List<PermissionInfo> permissions = packages.queryPermissionsByGroup(group, 0);
            if (permissions == null) return;
            for (PermissionInfo info : permissions) {
                if ("android".equals(info.packageName)) result.put(info.name, info);
            }
        } catch (PackageManager.NameNotFoundException ignored) { }
    }

    private List<String> declaredPermissions() {
        try {
            String[] names = context.getPackageManager().getPackageInfo(
                context.getPackageName(), PackageManager.GET_PERMISSIONS).requestedPermissions;
            return names == null ? Collections.emptyList() : Arrays.asList(names);
        } catch (PackageManager.NameNotFoundException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private JSONObject permissionList() throws JSONException {
        JSONArray rows = new JSONArray();
        List<String> declared = declaredPermissions();
        for (String name : declared) rows.put(permission(name));
        return response("ok", "permissions", rows);
    }

    private JSONObject permission(String name) throws JSONException {
        try {
            return permission(name, context.getPackageManager().getPermissionInfo(name, 0), declaredPermissions());
        } catch (PackageManager.NameNotFoundException failure) {
            return permission(name, null, declaredPermissions());
        }
    }

    private JSONObject permission(String name, PermissionInfo info, List<String> declared) throws JSONException {
        return new JSONObject().put("name", name)
            .put("known", info != null)
            .put("declared", declared.contains(name))
            .put("granted", Manifest.permission.MANAGE_EXTERNAL_STORAGE.equals(name)
                ? SharedStorage.granted() : context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED)
            .put("runtime", info != null && info.getProtection() == PermissionInfo.PROTECTION_DANGEROUS)
            .put("protection", info == null ? JSONObject.NULL : info.getProtection())
            .put("protection_flags", info == null ? JSONObject.NULL : info.getProtectionFlags())
            .put("hard_restricted", info != null && (info.flags & PermissionInfo.FLAG_HARD_RESTRICTED) != 0);
    }

    private JSONObject storage(String path) {
        if (!SharedStorage.supported()) return response("unsupported");
        // Match a volume by prefix only. Never stat a caller-supplied path outside PRoot.
        if (path != null && (!path.startsWith("/") || (path + "/").contains("/../"))) {
            throw new IllegalArgumentException("Use an absolute storage path without '..'.");
        }
        JSONArray volumes = new JSONArray();
        for (SharedStorage.Volume volume : SharedStorage.volumes(context)) {
            if (path != null && !volume.matches(path)) continue;
            JSONObject row = response(null, "name", volume.name,
                "path", volume.path == null ? JSONObject.NULL : volume.path,
                "uuid", volume.uuid == null ? JSONObject.NULL : volume.uuid,
                "primary", volume.primary, "removable", volume.removable, "emulated", volume.emulated,
                "state", volume.state, "readable", volume.readable, "writable", volume.writable);
            if (path != null) return response("ok", "granted", SharedStorage.granted(), "volume", row);
            volumes.put(row);
        }
        if (path != null) return response("not_found");
        return response("ok", "granted", SharedStorage.granted(), "volumes", volumes);
    }

    private JSONObject smsList(int limit) throws JSONException {
        JSONArray messages = new JSONArray();
        String[] columns = {Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE};
        try (Cursor cursor = context.getContentResolver().query(Telephony.Sms.CONTENT_URI, columns,
            null, null, Telephony.Sms.DATE + " DESC")) {
            if (cursor == null) return response("unavailable");
            while (messages.length() < limit && cursor.moveToNext()) {
                messages.put(new JSONObject().put("id", cursor.getLong(0)).put("address", cursor.getString(1))
                    .put("body", cursor.getString(2)).put("date_ms", cursor.getLong(3)));
            }
        }
        return response("ok", "messages", messages);
    }

    private static JSONObject parseIntentRequest(String input) throws JSONException {
        JSONTokener parser = new JSONTokener(input);
        Object value = parser.nextValue();
        if (!(value instanceof JSONObject) || parser.nextClean() != 0) {
            throw new IllegalArgumentException("Expected one JSON intent object.");
        }
        JSONObject request = (JSONObject) value;
        for (java.util.Iterator<String> keys = request.keys(); keys.hasNext(); ) {
            String key = keys.next();
            switch (key) {
                case "mode": case "action": case "data": case "mime":
                case "component": case "package": case "categories": case "extras": case "timeout":
                    break;
                default:
                    throw new IllegalArgumentException("Unknown intent field " + key + ".");
            }
        }
        return request;
    }

    private JSONObject sendIntent(JSONObject request) throws Exception {
        String mode = intentString(request, "mode");
        if (mode == null) throw new IllegalArgumentException("Specify an intent mode.");
        Object seconds = request.opt("timeout");
        int timeout = 60;
        if (seconds != null) {
            if (!(seconds instanceof Integer)) throw new IllegalArgumentException("timeout must be an integer.");
            timeout = bounded(seconds.toString(), 1, 180);
        }
        Intent intent = buildIntent(request);
        switch (mode) {
            case "activity":
            case "activity_result":
                return interact(new Interaction(mode.equals("activity_result") ? "result" : "start", null, intent), timeout);
            case "broadcast":
            case "ordered_broadcast":
                if (intent.getComponent() == null && intent.getPackage() == null) {
                    throw new IllegalArgumentException("Specify a package or component for a broadcast.");
                }
                if (mode.equals("broadcast")) {
                    context.sendBroadcast(intent);
                    return response("submitted");
                }
                CompletableFuture<JSONObject> result = new CompletableFuture<>();
                context.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        result.complete(response("ok", "kind", "ordered_broadcast", "result_code", getResultCode(),
                            "data", getResultData(), "extras", describe(getResultExtras(false))));
                    }
                }, MAIN, Activity.RESULT_CANCELED, null, null);
                return await(result, timeout);
            default:
                throw new IllegalArgumentException("Unknown intent mode.");
        }
    }

    private static String intentString(JSONObject request, String key) {
        Object value = request.opt(key);
        if (value == null) return null;
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IllegalArgumentException(key + " must be a nonempty string.");
        }
        return (String) value;
    }

    private Intent buildIntent(JSONObject request) throws JSONException {
        String action = intentString(request, "action");
        String component = intentString(request, "component");
        if (action == null && component == null) throw new IllegalArgumentException("Specify an action or component.");
        if (action != null && !action.matches("[A-Za-z0-9_.-]+")) throw new IllegalArgumentException("Invalid intent action.");
        Intent intent = new Intent(action);
        String target = intentString(request, "package");
        if (component != null) {
            if (target != null) throw new IllegalArgumentException("Choose either component or package.");
            ComponentName name = ComponentName.unflattenFromString(component);
            if (name == null || name.getPackageName().isEmpty()) throw new IllegalArgumentException("Expected PACKAGE/CLASS.");
            target = name.getPackageName();
            intent.setComponent(name);
        } else if (target != null) {
            intent.setPackage(target);
        }
        if (context.getPackageName().equals(target) || "android".equals(target)) {
            throw new IllegalArgumentException("The bridge targets external app components.");
        }
        String data = intentString(request, "data");
        Uri uri = data == null ? null : Uri.parse(data);
        if (uri != null && (uri.getScheme() == null || "file".equalsIgnoreCase(uri.getScheme())
            || "intent".equalsIgnoreCase(uri.getScheme()) || "content".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalArgumentException("This URI scheme is unavailable for outgoing intents.");
        }
        intent.setDataAndType(uri, intentString(request, "mime"));
        if (request.has("categories")) {
            JSONArray categories = request.getJSONArray("categories");
            for (int i = 0; i < categories.length(); i++) {
                Object category = categories.get(i);
                if (!(category instanceof String) || ((String) category).isEmpty()) {
                    throw new IllegalArgumentException("Categories must be nonempty strings.");
                }
                intent.addCategory((String) category);
            }
        }

        if (!request.has("extras")) return intent;
        JSONObject extras = request.getJSONObject("extras");
        for (java.util.Iterator<String> keys = extras.keys(); keys.hasNext(); ) {
            String key = keys.next();
            Object value = extras.get(key);
            if (value instanceof String) intent.putExtra(key, (String) value);
            else if (value instanceof Boolean) intent.putExtra(key, (Boolean) value);
            else if (value instanceof Integer) intent.putExtra(key, (Integer) value);
            else if (value instanceof Long) intent.putExtra(key, (Long) value);
            else if (value instanceof Double) intent.putExtra(key, (Double) value);
            else throw new IllegalArgumentException("Extras must use strings, booleans or numbers.");
        }
        return intent;
    }

    private JSONObject listen(String action, int timeout) throws Exception {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                result.complete(response("ok", "event", describe(intent)));
            }
        };
        IntentFilter filter = new IntentFilter(action);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver, filter);
        try {
            return await(result, timeout);
        } finally {
            context.unregisterReceiver(receiver);
        }
    }

    private JSONObject readDocument(String id) {
        byte[] bytes;
        synchronized (DOCUMENTS) {
            bytes = DOCUMENTS.get(id);
        }
        return bytes == null ? response("not_found")
            : response("ok", "base64", Base64.encodeToString(bytes, Base64.NO_WRAP));
    }

    static byte[] captureDocument(Context context, Uri uri) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("No reader for the selected document.");
            return read(input, DOCUMENT_LIMIT);
        }
    }

    static String rememberDocument(byte[] bytes) {
        synchronized (DOCUMENTS) {
            if (DOCUMENTS.size() >= 8) DOCUMENTS.remove(DOCUMENTS.keySet().iterator().next());
            String id = UUID.randomUUID().toString();
            DOCUMENTS.put(id, bytes);
            return id;
        }
    }

    private JSONObject interact(Interaction interaction, int timeout) throws Exception {
        if (!INTERACTION.compareAndSet(null, interaction)) return response("busy");
        try {
            MAIN.post(() -> {
                if (INTERACTION.get() != interaction) return;
                Activity activity = foreground;
                if (activity == null || activity.isFinishing()) {
                    interaction.complete(response("needs_user_action", "message", "Open Debian Shell before retrying."));
                    return;
                }
                try {
                    activity.startActivity(new Intent(activity, AndroidCliActivity.class).putExtra("id", interaction.id));
                } catch (RuntimeException failure) {
                    interaction.complete(response("failed", "message", "Unable to open the confirmation screen."));
                }
            });
            return await(interaction.reply, timeout);
        } finally {
            INTERACTION.compareAndSet(interaction, null);
        }
    }

    static Interaction findInteraction(String id) {
        Interaction interaction = INTERACTION.get();
        return interaction != null && interaction.id.equals(id) ? interaction : null;
    }

    private static JSONObject await(CompletableFuture<JSONObject> response, int timeout) throws Exception {
        try {
            return response.get(timeout, TimeUnit.SECONDS);
        } catch (TimeoutException failure) {
            return response("timeout");
        }
    }

    static JSONObject describe(Intent intent) {
        if (intent == null) return new JSONObject();
        JSONObject result = response(null, "action", intent.getAction());
        put(result, "uri", intent.getDataString());
        put(result, "mime", intent.getType());
        put(result, "extras", describe(intent.getExtras()));
        return result;
    }

    static JSONObject describe(Bundle bundle) {
        JSONObject result = new JSONObject();
        if (bundle == null) return result;
        try {
            bundle.setClassLoader(null);
            for (String key : bundle.keySet()) {
                Object value = bundle.get(key);
                if (value instanceof String || value instanceof Boolean || value instanceof Number) put(result, key, value);
            }
        } catch (RuntimeException malformed) {
            put(result, "unreadable_extras", true);
        }
        return result;
    }

    static JSONObject response(String status, Object... fields) {
        JSONObject result = new JSONObject();
        if (status != null) put(result, "status", status);
        for (int i = 0; i < fields.length; i += 2) put(result, (String) fields[i], fields[i + 1]);
        return result;
    }

    private static void put(JSONObject object, String key, Object value) {
        try {
            object.put(key, value);
        } catch (JSONException invalid) {
            // Incoming primitive values may include non-finite floats.
        }
    }

    private static byte[] read(InputStream input, int maximum) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int count; (count = input.read(buffer)) != -1; ) {
            if (result.size() + count > maximum) throw new IOException("Input exceeds bridge limit.");
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    private static String phoneNumber(String number) {
        if (!number.matches("\\+?[0-9][0-9 ()-]{2,30}")) throw new IllegalArgumentException("Invalid phone number.");
        return number;
    }

    private static String permissionName(String name) {
        return name.indexOf('.') >= 0 ? name : "android.permission." + name;
    }

    private static void exact(List<String> inputs, int count) {
        if (inputs.size() != count) throw new IllegalArgumentException("Unexpected arguments.");
    }

    private static int bounded(String value, int min, int max) {
        int number = Integer.parseInt(value);
        if (number < min || number > max) throw new IllegalArgumentException("Expected a number from " + min + " to " + max + ".");
        return number;
    }

    static final class Interaction {
        final String id = UUID.randomUUID().toString();
        final String operation;
        final String permission;
        final Intent intent;
        final CompletableFuture<JSONObject> reply = new CompletableFuture<>();

        Interaction(String operation, String permission, Intent intent) {
            this.operation = operation;
            this.permission = permission;
            this.intent = intent;
        }

        void complete(JSONObject result) {
            reply.complete(result);
        }
    }

    private static final class Options {
        private final Map<String, List<String>> values = new LinkedHashMap<>();

        Options(List<String> args, String... accepted) {
            List<String> supported = Arrays.asList(accepted);
            for (int i = 0; i < args.size(); i++) {
                String key = args.get(i);
                if (!supported.contains(key)) throw new IllegalArgumentException("Unknown option " + key + ".");
                boolean flag = key.equals("--for-result") || key.equals("--ordered");
                if (!flag && i + 1 == args.size()) throw new IllegalArgumentException("Missing value for " + key + ".");
                if (!key.equals("--category") && values.containsKey(key)) throw new IllegalArgumentException("Duplicate " + key + ".");
                values.computeIfAbsent(key, ignored -> new java.util.ArrayList<>()).add(flag ? "" : args.get(++i));
            }
        }

        boolean has(String key) { return values.containsKey(key); }

        List<String> values(String key) {
            return values.getOrDefault(key, Collections.emptyList());
        }

        String one(String key, String fallback) {
            return has(key) ? values.get(key).get(0) : fallback;
        }

        String required(String key) {
            String value = one(key, null);
            if (value == null || value.isEmpty()) throw new IllegalArgumentException("Missing " + key + ".");
            return value;
        }

        int timeout() { return bounded(one("--timeout", "60"), 1, 180); }
    }
}
