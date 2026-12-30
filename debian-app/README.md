# Debian Shell APK

`io.termax.debian` is an ARM64 app built with the Termux terminal view and PTY. The first launch installs Debian 13 Slim into app-private storage and opens Bash as the single interactive guest user. The guest `root` password is locked, and PRoot emulates UID 0 within the Android app's UID. Debian system accounts remain available for package management. The APK installs without opening a network connection. The launcher uses the active Android network's DNS servers when available and otherwise keeps the image's `resolv.conf`.

Build with JDK 17, the Android SDK and repository NDK, Python 3.11 or newer, and `dpkg-deb` on a Debian-compatible build host.

```sh
./gradlew :debian-app:assembleRelease
```

Gradle verifies and packages the inputs pinned in [prepare-payload.py](prepare-payload.py). The ARM64 Debian filesystem comes from the [Docker Official Image](https://hub.docker.com/_/debian/) and keeps package notices under `/usr/share/doc`. The native runtime comes from [Termux Packages](https://github.com/termux/termux-packages), with [PRoot source](https://github.com/termux/proot/tree/v5.1.107.106), [talloc source](https://www.samba.org/ftp/talloc/), and [libandroid-shmem source](https://github.com/termux/libandroid-shmem). The build uses Android's native library directory for the tracer and loader. It edits the upstream ELF runpath and talloc library name to match the APK layout. The release APK is built unsigned so updates can be signed with the same key as the first installation.

Run these commands after opening the app.

```sh
cat /etc/os-release
dpkg --print-architecture
/usr/bin/env
getconf GNU_LIBC_VERSION
apt-get update
```
