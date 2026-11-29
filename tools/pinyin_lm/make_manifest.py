#!/usr/bin/env python3
"""Writes pinyin_models.json for a directory of built models.

Upload the .dat files and this manifest to the same GitHub release. Devices
download a model when its "version" exceeds the installed one, so pass a
higher --version whenever a model changes.
"""
import argparse
import hashlib
import json
import os


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("model_dir")
    ap.add_argument("--version", type=int, required=True)
    args = ap.parse_args()

    models = {}
    for name in sorted(os.listdir(args.model_dir)):
        if not name.endswith(".dat"):
            continue
        path = os.path.join(args.model_dir, name)
        h = hashlib.sha256()
        with open(path, "rb") as f:
            for chunk in iter(lambda: f.read(1 << 20), b""):
                h.update(chunk)
        models[name] = {"version": args.version, "size": os.path.getsize(path),
                        "sha256": h.hexdigest()}
    with open(os.path.join(args.model_dir, "pinyin_models.json"), "w") as f:
        json.dump({"models": models}, f, indent=2)
        f.write("\n")


if __name__ == "__main__":
    main()
