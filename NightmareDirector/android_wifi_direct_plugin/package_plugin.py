#!/usr/bin/env python3
"""Package compiled Android plugin using Godot 4.2+ v2 EditorExportPlugin."""
from pathlib import Path
import shutil, sys, zipfile
root=Path(__file__).resolve().parent
aar_dir=root/"build/outputs/aar"
releases=sorted(aar_dir.glob("*-release.aar"))
if len(releases)!=1:
    sys.exit(f"Expected exactly one release AAR in {aar_dir}; found {len(releases)}")
with zipfile.ZipFile(releases[0]) as z:
    if z.testzip() is not None or "classes.jar" not in z.namelist():
        sys.exit("Invalid release AAR")
target=root.parent/"addons/nightmare_wifi_direct/bin"
target.mkdir(parents=True,exist_ok=True)
shutil.copy2(releases[0],target/"NightmareWifiDirect.aar")
print("Installed Godot 4.2+ v2 plugin AAR:",target/"NightmareWifiDirect.aar")
