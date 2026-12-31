# Debian Shell APK

`io.termax.debian` is an ARM64 app built with the Termux terminal view and PTY. The first launch installs Debian 13 Slim into app-private storage and opens Bash as the single interactive guest user. The guest `root` password is locked, and PRoot emulates UID 0 within the Android app's UID. Debian system accounts remain available for package management. The APK installs without opening a network connection. The launcher uses the active Android network's DNS servers when available and otherwise keeps the image's `resolv.conf`.

Build on an x86-64 Linux host with JDK 17, the Android SDK and repository NDK, Python 3.11 or newer, GNU Make, `readelf`, and `dpkg-deb`.

```sh
./gradlew :debian-app:assembleRelease
```

Gradle verifies the inputs pinned in [prepare-payload.py](prepare-payload.py). The ARM64 Debian filesystem comes from the [Docker Official Image](https://hub.docker.com/_/debian/) and keeps package notices under `/usr/share/doc`. The NDK builds [PRoot 5.1.107.107](https://github.com/termux/proot/tree/v5.1.107.107) with the [AArch64 loader stack alignment fix](https://github.com/termux/proot/commit/2977dee). The build takes talloc and libandroid-shmem from [Termux Packages](https://github.com/termux/termux-packages) and adapts their ELF runpaths and the talloc library name to the APK layout. The app starts the tracer and loader from Android's native library directory. The release APK is built unsigned so updates can be signed with the same key as the first installation.

This app targets Android API 36 and supports API 28 and newer. Release builds use R8 and store the Debian filesystem as one XZ stream, which the app extracts on first launch.

Run these commands after opening the app.

```sh
cat /etc/os-release
dpkg --print-architecture
/usr/bin/env
getconf GNU_LIBC_VERSION
apt-get update
```

## Background services

Install the supervisor and any daemons you want inside Debian.

```sh
apt update
apt install --no-install-recommends runit openssh-server cron
```

A host embedding Debian Shell may provision a private copy of the Debian runit tools in `/opt/debian-shell/runit/usr/bin`. The service bridge falls back to that directory when the tools are absent from the normal PATH. This leaves dpkg and login shells unchanged. With just the private copy, use the Services UI or `/opt/debian-shell/runit/usr/bin/sv status NAME` in a terminal. Installing runit through APT still works.

Open **Services** from the terminal toolbar, enable the desired services and tap **Start supervisor**. Enabling adds a persistent link under `/etc/debian-shell/service`. While runit is active, use the app or `sv status ssh`, `sv stop ssh`, or `sv restart ssh` in Bash. A service stopped with `sv stop` starts again with the next supervisor. **Disable and stop** removes it from the next startup. A failed daemon restarts while runit is supervising it.

Android keeps the supervisor in a foreground service with a notification. Leaving the terminal, closing its shell or removing the app's task leaves the supervisor running while Android keeps the app process alive. **Stop supervisor** stops the daemons and disables automatic startup on the next app launch. If Android kills or force-stops the app, the daemons stop. Opening the app again starts the supervisor when its saved setting is enabled.

The SSH adapter listens on `127.0.0.1:22222` and accepts public keys from `/root/.ssh/authorized_keys`. To connect from another machine, use an existing SSH jump host on the device or another explicit forwarding setup. The cron adapter runs the root user's normal crontab with `cron -f`. It pre-creates cron's reboot marker for the PRoot filesystem, so `@reboot` jobs are skipped. Scheduled jobs can redirect stdout and stderr to a file. Cron only runs while the supervisor and Android process are alive.

The app discovers executable `run` scripts under `/etc/debian-shell/sv/<name>`, its SSH and cron adapters, and Debian package definitions under `/etc/sv` and `/usr/share/runit/sv`, in that order. Put custom definitions in `/etc/debian-shell/sv` before enabling them and run your program in the foreground using `exec`. To replace a selected definition with a custom one, disable it and enable it again. Debian's package-owned service directory remains separate from the app's enabled list.

Use **View logs** for the latest service output. The SSH and cron adapters send their console output through `svlogd` to `/var/log/debian-shell/<name>/current`. Custom services can use their own executable `log/run` and point it to the same location, or inherit the supervisor's console.

## Android command-line interface

The APK ships a statically linked C client. PRoot maps the app's native executable to `/usr/local/bin/android-cli` for both shell sessions and supervised services. Help is available locally. Other commands send arguments to the Android process over an app-private Unix socket and print a JSON reply. A nonzero exit status indicates that the request could not be completed, including when the user cancels.

Use the built-in Chinese help to look up permissions and copy complete Intent requests. The SMS and dialer examples open an editor or dial pad. The WeChat example targets `com.tencent.mm` for plain text sharing. Choose the recipient and confirm in the target app. A `submitted` reply indicates that Android accepted the launch request.

```sh
android-cli help
android-cli help app
android-cli help sms
android-cli help phone
android-cli help wechat
android-cli help permission READ_SMS
android-cli help permission CAMERA
android-cli help intent android.intent.action.SEND
android-cli help intent VIEW
android-cli help intent OPEN_DOCUMENT
android-cli help intent APPLICATION_DETAILS_SETTINGS
```

Run `android-cli app info` to query the installed Debian Shell APK, or `android-cli app info io.termax.debian` to specify its package name explicitly. A successful reply contains `package`, `versionName` (possibly null), `versionCode` and `targetSdk`. No runtime permission is required. Android can hide installed packages, so `not_found_or_not_visible` does not prove an app is absent.

The examples cover common cases. Other permission names and Intent actions use the same parameterized commands. Run `android-cli help permission NAME` or `android-cli help intent ACTION` for the general syntax and Android Developers and AOSP references when a name has no dedicated example.

```sh
android-cli permission catalog
android-cli permission list
android-cli permission check POST_NOTIFICATIONS
android-cli permission request POST_NOTIFICATIONS
android-cli permission settings
android-cli battery status
android-cli intent listen --action android.intent.action.BATTERY_CHANGED
android-cli intent start --action android.intent.action.OPEN_DOCUMENT --mime text/plain \
  --category android.intent.category.OPENABLE --for-result --timeout 120
```

On Android 11 or later, query the current user's volumes with `android-cli storage list`. Use `android-cli storage info /sdcard` or pass an Android volume path such as `/storage/1234-5678`. The latter command matches the volume containing a path without testing whether a particular file exists. The response reports the app's current [all files access](https://developer.android.com/training/data-storage/manage-all-files), mount state and access to each volume root. Detached media may have a null path. Android can deny directory listing on `/storage` itself.

For photos, downloads and documents, try direct file access first. If needed, run `android-cli permission request MANAGE_EXTERNAL_STORAGE --timeout 120` in the foreground, enable access in Settings and return. Restart affected terminals, agents and service supervisors after a permission change and retry the path before using a picker.

With permission, PRoot binds Android's app-visible `/storage` at the same path. Android manages hotplug underneath it, so rerun `storage list` after connecting a card or USB drive. The primary volume also gets the `/sdcard` alias and `EXTERNAL_STORAGE=/sdcard` when present at launch. All local processes, including SSH sessions, can modify or delete writable shared files. Other apps' private data remains protected.

Open the terminal on the phone before requesting a permission or launching an Android activity. Android shows its own permission prompt or app settings. The catalog reports the platform permissions visible to the app, and the request command accepts runtime permissions declared by Debian Shell. `sms list` requires `READ_SMS`, which Android restricts by install source as well as user consent. `sms compose` and `phone dial` open the system messaging or dialing UI.

`intent send` accepts one JSON object. Pass it as an argument or use `--stdin` to pass it from a file or pipe. The entire request including arguments and framing is limited to 16 KiB. For example, an agent can open the system dialer with this request.

```sh
android-cli --stdin intent send <<'JSON'
{"mode":"activity","action":"android.intent.action.DIAL","data":"tel:+12025550123"}
JSON
```

Set `mode` to `activity`, `activity_result`, `broadcast`, or `ordered_broadcast`. Supply an `action` or an explicit `component` in `PACKAGE/CLASS` form. Optional fields include `data` (URI), `mime`, `categories` (string array), `extras` (object with string, boolean, or numeric values), `package` (an alternative to `component`), and `timeout` (1 to 180 seconds, default 60). Broadcasts require a package or component. Android applies its existing component and permission checks. Outgoing URI schemes `file`, `content`, and `intent` are unavailable.

The `activity_result` and `ordered_broadcast` modes return Android's result code and supported data fields when the target provides them. If the document picker returns a readable URI, the bridge captures up to 1 MiB while Android's temporary grant is active. Use the returned `document_id` with `android-cli document read ID` to read the snapshot as Base64. Up to eight snapshots are kept in memory for the current app process. The `intent start` and `intent broadcast` flag forms use the same bridge. `intent listen` waits for one supported battery or power event.

Android permissions apply to Debian Shell's app UID. All processes using the bridge in that UID share these permissions. The request dispatcher is the point where a future agent policy can enforce per-agent rules once there are verifiable agent identities.

### Agent discovery

When preparing a new or existing Debian home, the app seeds `~/.agents/skills/android-cli/SKILL.md`. Pi, Codex, CodeBuddy and Doubao CLI can discover it from any working directory. Claude Code uses a relative symlink at `~/.claude/skills/android-cli` to the same directory. Upgrades replace only exact copies of the two previous bundled skills. User edits and existing Claude entries are preserved. No project files are changed.

Start a new agent session after upgrading. The agent must use this Debian home and enable personal skills. For hosts without skill discovery, include this hint in the agent's startup instructions: “For operations on this Android phone, run `android-cli help` in Debian Shell.” Discovery does not grant permissions or guarantee tool selection.
