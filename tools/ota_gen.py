#!/usr/bin/env python3
"""
Generate NPATCH01 binary incremental OTA patches and update-manifest.json
between baseline release APKs and a new release APK.
"""

import argparse
import gzip
import hashlib
import io
import json
import os
import struct
import zipfile
from typing import Dict, List, Tuple

MAGIC = b"NPATCH01"
OP_COPY = 0x01
OP_EXTRA = 0x03
BLOCK_SIZE = 1024
MIN_MATCH = 32


def sha256_bytes(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def read_apk_version(apk_path: str) -> Tuple[int, str]:
    # Fallback helper when caller doesn't specify explicit base metadata
    name = os.path.basename(apk_path)
    return 0, name


def build_rolling_patch(old_data: bytes, new_data: bytes) -> bytes:
    old_len = len(old_data)
    new_len = len(new_data)

    # Index 1KB aligned blocks of old_data -> first offset (and up to 4 candidates)
    index: Dict[bytes, List[int]] = {}
    for pos in range(0, old_len - BLOCK_SIZE + 1, BLOCK_SIZE):
        key = old_data[pos : pos + BLOCK_SIZE]
        bucket = index.get(key)
        if bucket is None:
            index[key] = [pos]
        elif len(bucket) < 4:
            bucket.append(pos)

    ops_buf = io.BytesIO()
    extra_buf = bytearray()

    def flush_extra():
        if extra_buf:
            ops_buf.write(struct.pack(">BI", OP_EXTRA, len(extra_buf)))
            ops_buf.write(extra_buf)
            extra_buf.clear()

    i = 0
    while i < new_len:
        matched_old = -1
        matched_len = 0

        if i + BLOCK_SIZE <= new_len:
            key = new_data[i : i + BLOCK_SIZE]
            candidates = index.get(key)
            if candidates:
                best_pos = -1
                best_len = 0
                for cand in candidates:
                    # Verify full 1KB match and greedily extend forward
                    if old_data[cand : cand + BLOCK_SIZE] == key:
                        cur_len = BLOCK_SIZE
                        max_ext = min(old_len - cand, new_len - i)
                        # Fast step extension in 4KB chunks first
                        while cur_len + 4096 <= max_ext and old_data[cand + cur_len : cand + cur_len + 4096] == new_data[i + cur_len : i + cur_len + 4096]:
                            cur_len += 4096
                        while cur_len < max_ext and old_data[cand + cur_len] == new_data[i + cur_len]:
                            cur_len += 1
                        if cur_len > best_len:
                            best_len = cur_len
                            best_pos = cand
                if best_len >= MIN_MATCH:
                    # Also extend backward into trailing extra_buf!
                    back = 0
                    max_back = min(best_pos, len(extra_buf))
                    while back < max_back and old_data[best_pos - 1 - back] == extra_buf[len(extra_buf) - 1 - back]:
                        back += 1
                    if back > 0:
                        del extra_buf[len(extra_buf) - back :]
                        best_pos -= back
                        best_len += back
                        i -= back
                    matched_old = best_pos
                    matched_len = best_len

        if matched_old >= 0:
            flush_extra()
            ops_buf.write(struct.pack(">BQI", OP_COPY, matched_old, matched_len))
            i += matched_len
        else:
            extra_buf.append(new_data[i])
            i += 1

    flush_extra()

    compressed = gzip.compress(ops_buf.getvalue(), compresslevel=9)
    header = MAGIC + sha256_bytes(old_data) + sha256_bytes(new_data) + struct.pack(">q", new_len)
    return header + compressed


def main():
    parser = argparse.ArgumentParser(description="Generate Neo OTA delta patches & update-manifest.json")
    parser.add_argument("--new-apk", required=True)
    parser.add_argument("--version-code", type=int, required=True)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--changelog", required=True)
    parser.add_argument("--release-base-url", default="https://github.com/EraserCN/neo/releases/latest/download")
    parser.add_argument("--out-dir", required=True)
    parser.add_argument(
        "--base",
        action="append",
        default=[],
        help="Baseline entry in format versionCode:versionName:/path/to/old.apk",
    )
    parser.add_argument(
        "--plugin-new-apk",
        default=None,
        help="New Gecko plugin APK; enables the plugin OTA block and plugin delta patches",
    )
    parser.add_argument(
        "--plugin-base",
        action="append",
        default=[],
        help="Plugin baseline entry in format versionCode:versionName:/path/to/old-plugin.apk",
    )
    parser.add_argument(
        "--plugin-version-code",
        type=int,
        default=None,
        help="Plugin versionCode (defaults to --version-code; plugin ships in lockstep with the app)",
    )
    parser.add_argument(
        "--plugin-version-name",
        default=None,
        help="Plugin versionName (defaults to --version-name)",
    )
    parser.add_argument(
        "--plugin-full-apk-name",
        default="neo-gecko-engine.apk",
        help="Release asset name of the full plugin APK used in the manifest URL",
    )
    args = parser.parse_args()

    os.makedirs(args.out_dir, exist_ok=True)
    with open(args.new_apk, "rb") as f:
        new_data = f.read()

    new_sha = hashlib.sha256(new_data).hexdigest()
    new_name = os.path.basename(args.new_apk)
    base_url = args.release_base_url.rstrip("/")

    patches_meta = []
    for entry in args.base:
        parts = entry.split(":", 2)
        if len(parts) != 3:
            raise ValueError(f"Invalid --base value: {entry}")
        old_code = int(parts[0])
        old_ver = parts[1]
        old_path = parts[2]
        with open(old_path, "rb") as f:
            old_data = f.read()
        old_sha = hashlib.sha256(old_data).hexdigest()
        patch_bytes = build_rolling_patch(old_data, new_data)
        patch_name = f"neo-delta-{old_code}-to-{args.version_code}.npatch"
        patch_out = os.path.join(args.out_dir, patch_name)
        with open(patch_out, "wb") as f:
            f.write(patch_bytes)
        patch_sha = hashlib.sha256(patch_bytes).hexdigest()
        ratio = (1.0 - len(patch_bytes) / len(new_data)) * 100.0
        print(f"Generated {patch_name}: {len(patch_bytes)/1024/1024:.2f} MiB (saved {ratio:.1f}% vs {len(new_data)/1024/1024:.2f} MiB)")
        patches_meta.append({
            "fromVersionCode": old_code,
            "fromVersionName": old_ver,
            "baseSha256": old_sha,
            "patchName": patch_name,
            "patchUrl": f"{base_url}/{patch_name}",
            "patchSize": len(patch_bytes),
            "patchSha256": patch_sha,
            "targetSha256": new_sha,
        })

    plugin_block = None
    if args.plugin_new_apk:
        with open(args.plugin_new_apk, "rb") as f:
            plugin_new_data = f.read()
        plugin_new_sha = hashlib.sha256(plugin_new_data).hexdigest()
        plugin_code = args.plugin_version_code if args.plugin_version_code is not None else args.version_code
        plugin_ver = args.plugin_version_name if args.plugin_version_name is not None else args.version_name
        plugin_full_name = args.plugin_full_apk_name
        plugin_patches_meta = []
        for entry in args.plugin_base:
            parts = entry.split(":", 2)
            if len(parts) != 3:
                raise ValueError(f"Invalid --plugin-base value: {entry}")
            old_code = int(parts[0])
            old_ver = parts[1]
            old_path = parts[2]
            with open(old_path, "rb") as f:
                old_data = f.read()
            old_sha = hashlib.sha256(old_data).hexdigest()
            patch_bytes = build_rolling_patch(old_data, plugin_new_data)
            patch_name = f"neo-gecko-delta-{old_code}-to-{plugin_code}.npatch"
            patch_out = os.path.join(args.out_dir, patch_name)
            with open(patch_out, "wb") as f:
                f.write(patch_bytes)
            patch_sha = hashlib.sha256(patch_bytes).hexdigest()
            ratio = (1.0 - len(patch_bytes) / len(plugin_new_data)) * 100.0
            print(f"Generated {patch_name}: {len(patch_bytes)/1024/1024:.2f} MiB (saved {ratio:.1f}% vs {len(plugin_new_data)/1024/1024:.2f} MiB)")
            plugin_patches_meta.append({
                "fromVersionCode": old_code,
                "fromVersionName": old_ver,
                "baseSha256": old_sha,
                "patchName": patch_name,
                "patchUrl": f"{base_url}/{patch_name}",
                "patchSize": len(patch_bytes),
                "patchSha256": patch_sha,
                "targetSha256": plugin_new_sha,
            })
        plugin_block = {
            "versionCode": plugin_code,
            "versionName": plugin_ver,
            "fullApkName": plugin_full_name,
            "fullApkUrl": f"{base_url}/{plugin_full_name}",
            "fullApkSize": len(plugin_new_data),
            "fullApkSha256": plugin_new_sha,
            "patches": plugin_patches_meta,
        }

    manifest = {
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "changelog": args.changelog,
        "fullApkName": new_name,
        "fullApkUrl": f"{base_url}/{new_name}",
        "fullApkSize": len(new_data),
        "fullApkSha256": new_sha,
        "patches": patches_meta,
    }
    if plugin_block is not None:
        manifest["plugin"] = plugin_block

    manifest_path = os.path.join(args.out_dir, "update-manifest.json")
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print(f"Wrote {manifest_path}")


if __name__ == "__main__":
    main()
