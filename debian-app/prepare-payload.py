#!/usr/bin/env python3
"""Collect the pinned ARM64 runtime and convert the Debian layer for Android."""

import hashlib
from io import BytesIO
import json
import lzma
import os
from pathlib import Path, PurePosixPath
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile


DEBIAN_MANIFEST = "ce37a7687975666b0c8a9df65d81d466f03c8bc7296f4e1d36ecc5e4a592e0e7"
DEBIAN_LAYER = "9ecb652be573c707bd41b8b97f2597c2edd52a5ca421b966f5c8fc8a118ba6ed"
TERMUX_POOL = "https://packages.termux.dev/apt/termux-main/pool/main/"
PROOT_VERSION = "5.1.107.107"
PROOT_COMMIT = "38186ea7fbdd3b2dafdac8c60d441b4933694109"
PROOT_SHA256 = "732fca1d50e79f6f5d3a9d9a480c05024b0399356ee1d6fb4b2b90fc551f6988"
PACKAGES = {
    "libtalloc": ("libt/libtalloc/libtalloc_2.6.0_aarch64.deb",
                  "9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d"),
    "libandroid-shmem": ("liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
                         "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6"),
}
PREFIX = "./data/data/com.termux/files/usr/"


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download(directory, filename, digest, request):
    path = directory / filename
    if path.is_file() and sha256(path) == digest:
        return path
    temporary = path.with_suffix(path.suffix + ".part")
    with urllib.request.urlopen(request, timeout=90) as response, temporary.open("wb") as output:
        shutil.copyfileobj(response, output)
    if sha256(temporary) != digest:
        raise ValueError(f"SHA-256 mismatch for {filename}")
    temporary.replace(path)
    return path


def get_debian_layer(directory):
    filename = "debian-trixie-slim-arm64.tar.gz"
    cached = directory / filename
    if cached.is_file() and sha256(cached) == DEBIAN_LAYER:
        return cached
    with urllib.request.urlopen(
        "https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/debian:pull",
        timeout=30,
    ) as response:
        token = json.load(response)["token"]
    request = urllib.request.Request(
        f"https://registry-1.docker.io/v2/library/debian/blobs/sha256:{DEBIAN_LAYER}"
    )
    request.add_unredirected_header("Authorization", f"Bearer {token}")
    return download(directory, filename, DEBIAN_LAYER, request)


def write_rootfs_zip(layer, destination):
    # Keep symlinks separate so installation never traverses one while writing a file.
    manifest = []
    apt_lists = PurePosixPath("var/lib/apt/lists")
    with tarfile.open(layer) as tar, zipfile.ZipFile(destination, "w", zipfile.ZIP_STORED) as archive:
        members = tar.getmembers()
        symlinks = {PurePosixPath(item.name) for item in members if item.issym()}
        for item in members:
            path = PurePosixPath(item.name)
            if path == PurePosixPath(".") and item.isdir():
                continue
            # The installer gives files a fresh mtime. APT could otherwise reuse the image's
            # expired indexes after an HTTP 304 instead of fetching current signed metadata.
            if path.is_relative_to(apt_lists) and not item.isdir():
                continue
            if path.is_absolute() or ".." in path.parts or any(parent in symlinks for parent in path.parents):
                raise ValueError(f"Unsafe Debian archive path {path}")
            if any(character in str(path) or character in item.linkname for character in "\t\r\n\0"):
                raise ValueError(f"Unsupported Debian archive path {path}")

            if item.issym():
                manifest.append(f"link\t{path}\t{item.linkname}\n")
                continue
            if item.isdir():
                archive.mkdir(f"root/{path}")
            elif item.isfile() or item.islnk():
                # Materialize archive hardlinks, even on Android filesystems that forbid link(2).
                if item.islnk() and not tar.getmember(item.linkname).isfile():
                    raise ValueError(f"Unsupported hardlink {path} -> {item.linkname}")
                entry = zipfile.ZipInfo(f"root/{path}")
                with archive.open(entry, "w") as output, tar.extractfile(item) as content:
                    shutil.copyfileobj(content, output)
            else:
                raise ValueError(f"Unsupported Debian archive entry {path}")
            manifest.append(f"{item.mode & 0o1777:o}\t{path}\n")

        entry = zipfile.ZipInfo("metadata.tsv")
        archive.writestr(entry, "".join(manifest))


def build_rootfs(layer, destination):
    # A seekable ZIP records sizes in the local headers for Android's ZipInputStream.
    with tempfile.TemporaryFile() as archive:
        write_rootfs_zip(layer, archive)
        archive.seek(0)
        with lzma.open(destination, "wb", preset=6) as compressed:
            shutil.copyfileobj(archive, compressed, length=1024 * 1024)


def replace_elf_string(data, original, replacement):
    """Edit a verified ELF in place, keeping every program header and segment offset."""
    original += b"\0"
    if len(replacement) >= len(original) or data.count(original) != 1:
        raise ValueError(f"Unexpected native binary string {original!r}")
    return data.replace(original, replacement.ljust(len(original), b"\0"))


def prepare_native_dependency(package, source, headers, native_directory, notices, name):
    unpacked = subprocess.run(["dpkg-deb", "--fsys-tarfile", package], check=True, capture_output=True)
    with tarfile.open(fileobj=BytesIO(unpacked.stdout)) as tar:
        copyright_entry = tar.getmember(f"{PREFIX}share/doc/{name}/copyright")
        if copyright_entry.issym():
            # Termux installs these two linked license texts through its base packages.
            license_name = {"GPL-2.0.txt": "GPL-2", "GPL-3.0.txt": "GPL-3"}[
                PurePosixPath(copyright_entry.linkname).name
            ]
            notice = (Path("/usr/share/common-licenses") / license_name).read_bytes()
        else:
            notice = tar.extractfile(copyright_entry).read()
        (notices / f"{name}.txt").write_bytes(notice)
        data = tar.extractfile(PREFIX + source).read()
        data = replace_elf_string(data, b"/data/data/com.termux/files/usr/lib", b"$ORIGIN")
        if name == "libtalloc":
            data = replace_elf_string(data, b"libtalloc.so.2", b"libtalloc.so")
        (native_directory / f"{name}.so").write_bytes(data)

        header = {"libtalloc": "talloc.h", "libandroid-shmem": "sys/shm.h"}[name]
        destination = headers / header
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(tar.extractfile(f"{PREFIX}include/{header}").read())


def build_proot(downloads, ndk, work, native_directory, notices):
    # This release includes upstream's AArch64 loader stack alignment fix (2977dee).
    source = download(downloads, f"proot-{PROOT_VERSION}.tar.gz", PROOT_SHA256,
                      f"https://codeload.github.com/termux/proot/tar.gz/{PROOT_COMMIT}")
    with tarfile.open(source) as archive:
        archive.extractall(work, filter="data")
    tree = work / f"proot-{PROOT_COMMIT}"
    toolchain = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    headers = shlex.quote(str(work / "include"))
    libraries = shlex.quote(str(native_directory))
    env = dict(os.environ, CPPFLAGS=f'-I{headers} -DARG_MAX=131072 -DVERSION=\\"{PROOT_VERSION}\\"',
               LDFLAGS=f"-L{libraries}")
    subprocess.run([
        "make", "-C", tree / "src", f"-j{min(os.cpu_count() or 1, 8)}",
        f"CC={shlex.quote(str(toolchain / 'aarch64-linux-android28-clang'))}",
        "PROOT_WITH_LIBANDROID_SHMEM=true", "HAS_LOADER_32BIT=",
        "PROOT_UNBUNDLE_LOADER=/libproot-loader.so", "proot",
    ], check=True, env=env)

    for executable, filename in (("proot", "libproot.so"), ("loader/loader", "libproot-loader.so")):
        subprocess.run([toolchain / "llvm-strip", "-o", native_directory / filename, tree / "src" / executable],
                       check=True)
    shutil.copyfile(tree / "COPYING", notices / "proot.txt")


def main(output, ndk):
    downloads = output.parent.parent / "payload-downloads"
    assets = output / "assets"
    notices = assets / "licenses"
    native_directory = output / "jniLibs" / "arm64-v8a"
    for directory in (downloads, notices, native_directory):
        directory.mkdir(parents=True, exist_ok=True)

    (assets / "debian.zip").unlink(missing_ok=True)
    build_rootfs(get_debian_layer(downloads), assets / "debian.zip.xz")
    with tempfile.TemporaryDirectory(prefix="debian-proot-") as directory:
        work = Path(directory)
        native_sources = {"libtalloc": "lib/libtalloc.so.2.6.0",
                          "libandroid-shmem": "lib/libandroid-shmem.so"}
        for name, (remote, digest) in PACKAGES.items():
            package = download(downloads, Path(remote).name, digest, TERMUX_POOL + remote)
            prepare_native_dependency(package, native_sources[name], work / "include", native_directory,
                                      notices, name)
        build_proot(downloads, ndk, work, native_directory, notices)
    (notices / "debian-image.txt").write_text(
        f"Docker Official Image library/debian:trixie-slim, linux/arm64\n"
        f"Manifest sha256:{DEBIAN_MANIFEST}\nLayer sha256:{DEBIAN_LAYER}\n"
        "Debian package notices are inside the rootfs under /usr/share/doc.\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    main(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
