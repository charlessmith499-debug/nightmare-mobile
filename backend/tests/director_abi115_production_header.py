#!/usr/bin/env python3
"""Fail-closed ABI115 header extension against the recovered production ABI114 layout.

Only edits a disposable CI source checkout, never the shipping ABI114 tree.
"""
from pathlib import Path
import hashlib
import re
import sys

header = Path(sys.argv[1])
original = header.read_bytes()
expected = "049ffc0f34e060293af6727eaa87478d8c5abbe4c94010ad96526b139abf7044"
if hashlib.sha256(original).hexdigest() != expected:
    raise SystemExit("ABI114 source layout changed; refusing ABI115 extension")
eol = "\r\n" if b"\r\n" in original else "\n"
text = original.decode("utf-8").replace("\r\n", "\n")
version = "#define DIT_ENGINE_ABI_VERSION 114"
tail = "  const char *studio_handoff_dir;\n} dit_video_params;"
if text.count(version) != 1 or text.count(tail) != 1:
    raise SystemExit("ABI114 version or video struct tail differs from verified production")
text = text.replace(version, "#define DIT_ENGINE_ABI_VERSION 115")
text = text.replace(tail, """  const char *studio_handoff_dir;
  // ABI115-only fields appended AFTER the complete ABI114 prefix.
  // Callers must negotiate ABI115 before passing this larger structure.
  const char *keep_latents_path;
  const char *continue_latents_path;
  int continue_frames;
} dit_video_params;""")
header.write_bytes(text.replace("\n", eol).encode("utf-8"))
print("ABI115 append-only header prepared from exact production ABI114 SHA256")
