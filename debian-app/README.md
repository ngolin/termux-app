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
