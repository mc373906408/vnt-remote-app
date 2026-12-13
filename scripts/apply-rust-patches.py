#!/usr/bin/env python3
"""Apply the Android compatibility fixes to the selected Rust checkout."""
import argparse
import hashlib
from pathlib import Path
import subprocess


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("rust_root", type=Path, help="Path to the vnt-remote Rust checkout")
args = parser.parse_args()
root = args.rust_root.resolve()
if not (root / "crates/vnt-android/src/media.rs").is_file():
    parser.error(f"Not a vnt-remote Rust checkout: {root}")

for patch in sorted(Path(__file__).resolve().with_name("rust-patches").glob("*.patch")):
    command = ["git", "-C", str(root), "apply"]
    reverse = subprocess.run(command + ["--reverse", "--check", str(patch)], capture_output=True)
    if reverse.returncode == 0:
        status = "already applied"
    else:
        check = subprocess.run(command + ["--check", str(patch)], capture_output=True, text=True)
        if check.returncode != 0:
            parser.exit(1, f"Cannot apply {patch.name} to {root}. Review the Rust ref and patch together.\n{check.stderr}")
        subprocess.run(command + [str(patch)], check=True)
        status = "applied"
    digest = hashlib.sha256(patch.read_bytes()).hexdigest()
    print(f"Rust patch: {patch.name} SHA256={digest} ({status})")
