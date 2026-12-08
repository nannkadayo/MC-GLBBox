"""Zips glbbox_mapctl/ into glbbox_mapctl.zip (forward slashes, pack.mcmeta at the root) and prints its SHA-1.
Usage:  python build_pack.py            -> glbbox_mapctl.zip next to this script
Put the zip into .minecraft/resourcepacks, or serve it from the server (server.properties: resource-pack=<url>,
resource-pack-sha1=<the printed sha1>)."""
import hashlib
import os
import zipfile

here = os.path.dirname(os.path.abspath(__file__))
src = os.path.join(here, "glbbox_mapctl")
out = os.path.join(here, "glbbox_mapctl.zip")
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for root, _, files in os.walk(src):
        for f in sorted(files):
            full = os.path.join(root, f)
            z.write(full, os.path.relpath(full, src).replace(os.sep, "/"))
with open(out, "rb") as fh:
    print(out)
    print("sha1:", hashlib.sha1(fh.read()).hexdigest())
