#!/usr/bin/env python3
"""Swap the real Dart AOT payload into a freshly built APK.

`flutter build apk` compiles lib/main.dart (a placeholder shell) and repackages
assets. The shipped UI lives in orig/libapp.so + orig/flutter_assets, so those
two are copied over the build output.

Rebuild with zipfile (not unzip/zip) so every entry keeps its original
compression method: assets/runtime/rootfs.tar.xz must stay STORED, and
resources.arsc must stay uncompressed, or the package is rejected at install.
"""
import os
import sys
import zipfile

SRC = os.environ.get("SRC_APK", "build/app/outputs/flutter-apk/app-release.apk")
DST = os.environ.get("DST_APK", "dist/unsigned.apk")
LIBAPP = os.environ.get("LIBAPP", "orig/libapp.so")
FLUTTER_ASSETS = os.environ.get("FLUTTER_ASSETS", "orig/flutter_assets")

SKIP_PREFIXES = ("META-INF/", "assets/flutter_assets/")
SKIP_EXACT = {"lib/arm64-v8a/libapp.so"}

if not os.path.isfile(SRC):
    sys.exit("source apk not found: " + SRC)
if not os.path.isfile(LIBAPP):
    sys.exit("original libapp.so not found: " + LIBAPP)

os.makedirs(os.path.dirname(DST) or ".", exist_ok=True)


def add(zout, filesystem_path, archive_name, compress_type):
    zi = zipfile.ZipInfo(archive_name)
    zi.compress_type = compress_type
    zi.external_attr = 0o644 << 16
    with open(filesystem_path, "rb") as fh:
        data = fh.read()
    zout.writestr(zi, data)
    return len(data)


copied = 0
added = 0
with zipfile.ZipFile(SRC) as zin, zipfile.ZipFile(DST, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        name = item.filename
        if name in SKIP_EXACT:
            continue
        if any(name.startswith(p) for p in SKIP_PREFIXES):
            continue
        data = zin.read(name)
        zi = zipfile.ZipInfo(name, item.date_time)
        zi.compress_type = item.compress_type
        zi.external_attr = item.external_attr
        zi.internal_attr = item.internal_attr
        zout.writestr(zi, data)
        copied += 1

    added += add(zout, LIBAPP, "lib/arm64-v8a/libapp.so", zipfile.ZIP_STORED)

    count = 0
    for root, _dirs, files in os.walk(FLUTTER_ASSETS):
        for f in files:
            full = os.path.join(root, f)
            rel = os.path.relpath(full, FLUTTER_ASSETS).replace(os.sep, "/")
            added += add(zout, full, "assets/flutter_assets/" + rel, zipfile.ZIP_DEFLATED)
            count += 1

print("copied entries: %d" % copied)
print("payload bytes added: %d (flutter_assets files: %d)" % (added, count))
print("wrote " + DST)
