#!/usr/bin/env python3
"""
Checks upstream `nolan2628/ZVE10-Plugin` & `nolan2628/ZVP-Share` for:
  1. New official Plugin Releases (updates `plugin_releases.csv` + `latest_observed_plugin`).
  2. Changes to firmware baseline byte anchors / boot_guard path in `probe_zve10_runtime.py`.
  3. Structural changes to `cmd_check` / `cmd_stage_tmp` / `cmd_enable_preload` / `cmd_disable_preload`
     or a new major release (>= v2.0), which require human review via PR/Issue.
  4. Live SD creative assets catalog (`sd_assets_catalog.json` + `default_sd_assets.json`):
     - Official LUT packs from `nolan2628/ZVE10-Plugin/assets/lut/`
     - Community LUT bundles from `nolan2628/ZVP-Share` (`data/catalog.json`)
     - All live Pose guide bundles from `nolan2628/ZVP-Share/poses/*/meta.json` + `bundle.zppose`

Outputs JSON summary to stdout and optionally writes updated files & GitHub Action outputs.
"""
from __future__ import annotations

import argparse
import ast
import datetime
import hashlib
import json
import os
import pathlib
import re
import subprocess
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
MANIFEST_PATH = ROOT / "manifest.json"
DEFAULT_MANIFEST_PATH = ROOT / "app" / "src" / "main" / "assets" / "default_manifest.json"
CATALOG_CSV_PATH = ROOT / "app" / "src" / "main" / "res" / "raw" / "plugin_releases.csv"
SD_ASSETS_PATH = ROOT / "sd_assets_catalog.json"
DEFAULT_SD_ASSETS_PATH = ROOT / "app" / "src" / "main" / "assets" / "default_sd_assets.json"

UPSTREAM_RELEASE_API = "https://api.github.com/repos/nolan2628/ZVE10-Plugin/releases/latest"
UPSTREAM_PROBE_URL = "https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/tools/probe_zve10_runtime.py"
UPSTREAM_LUT_DIR_API = "https://api.github.com/repos/nolan2628/ZVE10-Plugin/contents/assets/lut"
UPSTREAM_POSES_DIR_API = "https://api.github.com/repos/nolan2628/ZVP-Share/contents/poses"
UPSTREAM_POSE_RAW_BASE = "https://raw.githubusercontent.com/nolan2628/ZVP-Share/main/poses/"
UPSTREAM_LUT_RAW_BASE = "https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/assets/lut/"
UPSTREAM_SHARE_PAGES_BASE = "https://nolan2628.github.io/ZVP-Share/"
UPSTREAM_LOOKS_CATALOG_URL = f"{UPSTREAM_SHARE_PAGES_BASE}data/catalog.json"

ASSET_PATTERN = re.compile(r"^libzve10plugin-(full|lite)-(zh|en|vi|ja|th)\.so$")
SEMVER_PATTERN = re.compile(r"^[vV]?(\d+)\.(\d+)(?:\.(\d+))?")
TRACKED_FUNCS = ("cmd_check", "cmd_stage_tmp", "cmd_enable_preload", "cmd_disable_preload")

USE_CURL = False

LUT_DESCRIPTIONS = {
    "zvp_vlog_alchemy_11.zplook": (
        "lut-vlog-alchemy",
        "Vlog 炼金术精选（11 款）",
        "上游官方附加滤镜包（Leica / 胶片 / 日系通透等）",
        True,
    ),
    "zvp_default.zplook": (
        "lut-default-v2",
        "官方默认 V2 完整包（56 款）",
        "新版标定全系 56 款（索尼/富士/理光/松下/宾得/莱卡/ARRI/哈苏）",
        False,
    ),
    "zvp_v1.zplook": (
        "lut-classic-v1",
        "官方经典 V1 完整包（56 款）",
        "经典 V1 风格 56 款（精简版若裁剪 V1 可通过 SD 热加载）",
        False,
    ),
}


def http_get_bytes(url: str, accept: str = "*/*", range_header: str | None = None) -> bytes:
    token = os.environ.get("GITHUB_TOKEN", "").strip()
    if USE_CURL:
        cmd = ["curl.exe" if os.name == "nt" else "curl", "-fsSL", "-H", "User-Agent: ZVE10-Installer-Sync/1.1", "-H", f"Accept: {accept}"]
        if token and "api.github.com" in url:
            cmd += ["-H", f"Authorization: Bearer {token}"]
        if range_header:
            cmd += ["-r", range_header]
        cmd.append(url)
        return subprocess.check_output(cmd, timeout=30)
    headers = {"User-Agent": "ZVE10-Installer-Sync/1.1", "Accept": accept}
    if token and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {token}"
    if range_header:
        headers["Range"] = f"bytes={range_header}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read()


def http_get(url: str, accept: str = "*/*") -> str:
    return http_get_bytes(url, accept=accept).decode("utf-8")


def format_size(n: int) -> str:
    if n >= 1024 * 1024:
        return f"{n / (1024 * 1024):.2f} MB"
    if n >= 1024:
        return f"{round(n / 1024)} KB"
    return f"{n} B"


def parse_probe_constants_and_hashes(src: str) -> tuple[dict, dict[str, str]]:
    tree = ast.parse(src)
    lines = src.splitlines()
    constants: dict[str, object] = {}
    func_hashes: dict[str, str] = {}

    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            name = node.targets[0].id
            if name in (
                "NETSVC_SO_PATH", "NETSVC_EXPECT_OFFSET", "NETSVC_EXPECT_BYTES",
                "CAUTION_SO_PATH", "CAUTION_EXPECT_OFFSET", "CAUTION_EXPECT_BYTES",
                "REMOTE_BOOT_GUARD",
            ):
                try:
                    constants[name] = ast.literal_eval(node.value)
                except Exception:
                    pass
        elif isinstance(node, ast.FunctionDef) and node.name in TRACKED_FUNCS:
            seg = "\n".join(lines[node.lineno - 1 : node.end_lineno])
            func_hashes[node.name] = hashlib.sha256(seg.encode("utf-8")).hexdigest()[:16]

    return constants, func_hashes


def build_upstream_anchors(consts: dict) -> list[dict] | None:
    try:
        net_bytes = consts["NETSVC_EXPECT_BYTES"]
        caut_bytes = consts["CAUTION_EXPECT_BYTES"]
        if not isinstance(net_bytes, (bytes, bytearray)) or not isinstance(caut_bytes, (bytes, bytearray)):
            return None
        return [
            {
                "path": str(consts["NETSVC_SO_PATH"]),
                "offset": int(consts["NETSVC_EXPECT_OFFSET"]),
                "hex": bytes(net_bytes).hex(),
            },
            {
                "path": str(consts["CAUTION_SO_PATH"]),
                "offset": int(consts["CAUTION_EXPECT_OFFSET"]),
                "hex": bytes(caut_bytes).hex(),
            },
        ]
    except KeyError:
        return None


def sync_catalog_csv(release: dict, apply: bool) -> list[str]:
    tag = str(release.get("tag_name", "")).strip()
    existing_lines = CATALOG_CSV_PATH.read_text(encoding="utf-8").splitlines() if CATALOG_CSV_PATH.exists() else []
    existing_set = set(existing_lines)
    added: list[str] = []
    for asset in release.get("assets", []):
        name = str(asset.get("name", ""))
        m = ASSET_PATTERN.match(name)
        digest = str(asset.get("digest", ""))
        if not m or not digest.startswith("sha256:"):
            continue
        sha = digest.split(":", 1)[1].lower()
        if not re.fullmatch(r"[0-9a-f]{64}", sha):
            continue
        row = f"{sha},{tag},{m.group(1)},{m.group(2)}"
        if row not in existing_set:
            existing_lines.append(row)
            existing_set.add(row)
            added.append(row)
    if added and apply:
        CATALOG_CSV_PATH.write_text("\n".join(existing_lines) + "\n", encoding="utf-8")
    return added


def sync_sd_assets(apply: bool) -> tuple[bool, int, int]:
    """Build compact sd_assets_catalog.json from live ZVE10-Plugin & ZVP-Share repos."""
    luts: list[dict] = []
    # 1. Official LUT packs from ZVE10-Plugin/assets/lut/
    lut_entries = json.loads(http_get(UPSTREAM_LUT_DIR_API, "application/vnd.github+json"))
    lut_by_name = {x["name"]: x for x in lut_entries if x.get("type") == "file" and str(x.get("name", "")).endswith(".zplook")}
    ordered_names = list(LUT_DESCRIPTIONS.keys()) + sorted(k for k in lut_by_name if k not in LUT_DESCRIPTIONS)
    for fname in ordered_names:
        entry = lut_by_name.get(fname)
        if not entry:
            continue
        size = int(entry.get("size", 0))
        if fname in LUT_DESCRIPTIONS:
            pid, title, subtitle, rec = LUT_DESCRIPTIONS[fname]
        else:
            pid = "lut-" + re.sub(r"[^a-z0-9_-]+", "-", fname.removesuffix(".zplook").lower())
            title = fname.removesuffix(".zplook")
            subtitle = "上游官方滤镜包"
            rec = False
        luts.append({
            "id": pid,
            "title": title,
            "subtitle": subtitle,
            "file_name": fname,
            "raw_url": f"{UPSTREAM_LUT_RAW_BASE}{fname}",
            "size_bytes": size,
            "size_label": format_size(size),
            "recommended": rec,
        })

    # 2. Community LUT all-in-one bundle from ZVP-Share GitHub Pages (optional)
    try:
        share_looks = json.loads(http_get(UPSTREAM_LOOKS_CATALOG_URL))
        for b in share_looks.get("bundles", []):
            rel_file = str(b.get("file", ""))
            if not rel_file.endswith(".zplook"):
                continue
            fname = rel_file.rsplit("/", 1)[-1]
            if fname != "zve10_community_all.zplook":
                continue
            size = int(b.get("bytes", 0))
            cnt = int(b.get("count", 0))
            luts.append({
                "id": "lut-community-all",
                "title": f"ZVP-Share 社区精选合集（{cnt} 款）" if cnt else "ZVP-Share 社区精选合集",
                "subtitle": "上游社区滤镜实时汇总包（电影感 / 胶片 / 人像）",
                "file_name": fname,
                "raw_url": f"{UPSTREAM_SHARE_PAGES_BASE}{rel_file}",
                "size_bytes": size,
                "size_label": format_size(size),
                "recommended": True,
            })
    except Exception:
        pass

    # 3. Live Pose packs from ZVP-Share/poses/
    pose_dirs = json.loads(http_get(UPSTREAM_POSES_DIR_API, "application/vnd.github+json"))
    poses: list[dict] = []
    for item in sorted(pose_dirs, key=lambda x: str(x.get("name", ""))):
        if item.get("type") != "dir":
            continue
        pid = str(item["name"])
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", pid):
            continue
        try:
            sub = json.loads(http_get(f"{UPSTREAM_POSES_DIR_API}/{pid}", "application/vnd.github+json"))
        except Exception:
            continue
        files_map = {x["name"]: x for x in sub if x.get("type") == "file"}
        bundle_info = files_map.get("bundle.zppose")
        if not bundle_info:
            continue
        size = int(bundle_info.get("size", 0))
        if size < 32 or size > 2 * 1024 * 1024:
            continue
        meta: dict = {}
        if "meta.json" in files_map:
            try:
                meta = json.loads(http_get(f"{UPSTREAM_POSE_RAW_BASE}{pid}/meta.json"))
            except Exception:
                meta = {}
        # Read 16-byte header to get exact view_count (uint16 LE at offset 12)
        view_count = int(meta.get("view_count", 0) or 0)
        if view_count <= 0:
            try:
                hdr = http_get_bytes(f"{UPSTREAM_POSE_RAW_BASE}{pid}/bundle.zppose", range_header="0-15")
                if len(hdr) >= 14 and hdr[:8] == b"ZPPOS01\x00":
                    view_count = int.from_bytes(hdr[12:14], "little")
            except Exception:
                view_count = 0

        raw_name = str(meta.get("name") or meta.get("name_en") or pid).strip()
        desc = str(meta.get("description") or meta.get("description_en") or "").strip()
        cat_zh = str(meta.get("category_zh") or meta.get("category") or "").strip()
        fast_cache = size <= 512 * 1024
        title = f"{raw_name}（{view_count} 姿）" if view_count > 0 and f"{view_count}" not in raw_name else raw_name
        short_desc = desc.split("。", 1)[0].strip() if desc else "上游 ZVP-Share 姿势线稿包"
        if len(short_desc) > 48:
            short_desc = short_desc[:47] + "…"
        tag_note = "≤512KB RAM 秒切" if fast_cache else "高细节大包（按需读取）"
        subtitle = f"{cat_zh + ' · ' if cat_zh else ''}{short_desc} · {tag_note}"
        poses.append({
            "id": pid,
            "title": title,
            "subtitle": subtitle,
            "file_name": f"{pid}.zppose",
            "raw_url": f"{UPSTREAM_POSE_RAW_BASE}{pid}/bundle.zppose",
            "size_bytes": size,
            "size_label": format_size(size),
            "view_count": view_count,
            "category": cat_zh or "姿势",
            "recommended": fast_cache,
        })

    # Sort fast-cache (<=512KB) packs first, then larger packs
    poses.sort(key=lambda p: (not p["recommended"], p["id"]))

    if not poses or not luts:
        return False, len(luts), len(poses)

    old_data = json.loads(SD_ASSETS_PATH.read_text(encoding="utf-8")) if SD_ASSETS_PATH.exists() else {}
    old_comparable = {"luts": old_data.get("luts", []), "poses": old_data.get("poses", [])}
    new_comparable = {"luts": luts, "poses": poses}
    changed = old_comparable != new_comparable

    if changed and apply:
        today = datetime.datetime.now(datetime.timezone.utc).strftime("%Y.%m.%d")
        old_ver = str(old_data.get("catalog_version", ""))
        seq = int(old_ver.split(".")[-1]) + 1 if old_ver.startswith(today + ".") and old_ver.split(".")[-1].isdigit() else 1
        catalog = {
            "schema_version": 1,
            "catalog_version": f"{today}.{seq}",
            "luts": luts,
            "poses": poses,
        }
        rendered = json.dumps(catalog, indent=2, ensure_ascii=False) + "\n"
        SD_ASSETS_PATH.write_text(rendered, encoding="utf-8")
        DEFAULT_SD_ASSETS_PATH.write_text(rendered, encoding="utf-8")

    return changed, len(luts), len(poses)


def main() -> int:
    global USE_CURL
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="Compare only; do not modify files")
    parser.add_argument("--use-curl", action="store_true", help="Use system curl instead of Python urllib")
    parser.add_argument("--github-output", type=pathlib.Path, help="Optional GITHUB_OUTPUT path")
    parser.add_argument("--report-file", type=pathlib.Path, help="Optional Markdown report output path")
    args = parser.parse_args()
    USE_CURL = args.use_curl

    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    release = json.loads(http_get(UPSTREAM_RELEASE_API, "application/vnd.github+json"))
    probe_src = http_get(UPSTREAM_PROBE_URL)

    tag = str(release.get("tag_name", "")).strip()
    m_ver = SEMVER_PATTERN.match(tag)
    upstream_major = int(m_ver.group(1)) if m_ver else -1
    supported_major = int(manifest.get("supported_plugin_major", 1))

    consts, new_hashes = parse_probe_constants_and_hashes(probe_src)
    new_anchors = build_upstream_anchors(consts)
    new_bg = consts.get("REMOTE_BOOT_GUARD")

    old_anchors = manifest.get("anchors", [])
    old_bg = manifest.get("install", {}).get("boot_guard_path")
    old_hashes = manifest.get("upstream_probe_hashes", {})

    changed_funcs = [
        fn for fn in TRACKED_FUNCS
        if new_hashes.get(fn) and old_hashes.get(fn) != new_hashes.get(fn)
    ]
    anchors_changed = new_anchors is not None and new_anchors != old_anchors
    bg_changed = isinstance(new_bg, str) and new_bg != old_bg
    major_bumped = upstream_major > supported_major
    tag_changed = tag and tag != manifest.get("latest_observed_plugin")

    added_csv = sync_catalog_csv(release, apply=not args.dry_run)
    assets_changed, lut_count, pose_count = sync_sd_assets(apply=not args.dry_run)

    # Decide tier: none | safe_auto | pr_review | issue_alert
    alerts: list[str] = []
    if major_bumped:
        alerts.append(f"上游发布了新的主版本 `{tag}`（当前安装器仅放行 `v{supported_major}.x`），可能存在安装路径或写操作变更！")
    if changed_funcs:
        alerts.append(f"上游 `probe_zve10_runtime.py` 核心函数代码变更：`{', '.join(changed_funcs)}` — 请人工核对是否引入新写操作！")
    if new_anchors is None:
        alerts.append("未能从上游 `probe_zve10_runtime.py` 解析出基线字节锚点常量，脚本结构可能已重构！")

    if alerts:
        action = "issue_alert"
    elif anchors_changed or bg_changed:
        action = "pr_review"
    elif added_csv or tag_changed or assets_changed:
        action = "safe_auto"
    else:
        action = "none"

    if not args.dry_run and action in ("safe_auto", "pr_review") and (added_csv or tag_changed or anchors_changed or bg_changed):
        today = datetime.datetime.now(datetime.timezone.utc).strftime("%Y.%m.%d")
        old_mv = str(manifest.get("manifest_version", ""))
        seq = int(old_mv.split(".")[-1]) + 1 if old_mv.startswith(today + ".") and old_mv.split(".")[-1].isdigit() else 1
        manifest["manifest_version"] = f"{today}.{seq}"
        if tag:
            manifest["latest_observed_plugin"] = tag
        if anchors_changed and new_anchors is not None:
            manifest["anchors"] = new_anchors
        if bg_changed and isinstance(new_bg, str):
            manifest["install"]["boot_guard_path"] = new_bg
        rendered = json.dumps(manifest, indent=2, ensure_ascii=False) + "\n"
        MANIFEST_PATH.write_text(rendered, encoding="utf-8")
        DEFAULT_MANIFEST_PATH.write_text(rendered, encoding="utf-8")

    report_lines = [
        f"## 上游 `ZVE10-Plugin` & `ZVP-Share` 同步巡检报告（`{tag}`）",
        "",
        f"- **判定级别**：`{action}`",
        f"- **上游最新版本**：`{tag}`（安装器当前放行 `v{supported_major}.x`）",
        f"- **新增版本识别记录**：`{len(added_csv)}` 条",
        f"- **滤镜/姿势云端目录变更**：`{assets_changed}`（滤镜 `{lut_count}` 包 · 姿势 `{pose_count}` 包）",
        f"- **基线锚点变更**：`{anchors_changed}`",
        f"- **看门狗路径变更**：`{bg_changed}`",
        f"- **核心脚本函数变更**：`{', '.join(changed_funcs) if changed_funcs else '无'}`",
    ]
    if alerts:
        report_lines += ["", "### ⚠️ 需要人工核对的告警"] + [f"- {a}" for a in alerts]
    if anchors_changed:
        report_lines += [
            "",
            "### 基线锚点对比",
            f"- 旧：`{json.dumps(old_anchors)}`",
            f"- 新：`{json.dumps(new_anchors)}`",
        ]
    report_text = "\n".join(report_lines) + "\n"

    if args.report_file:
        args.report_file.write_text(report_text, encoding="utf-8")

    if args.github_output:
        with args.github_output.open("a", encoding="utf-8") as f:
            f.write(f"action={action}\n")
            f.write(f"tag={tag}\n")
            f.write(f"added_csv={len(added_csv)}\n")
            f.write(f"assets_changed={str(assets_changed).lower()}\n")

    print(json.dumps({
        "action": action,
        "tag": tag,
        "added_csv": len(added_csv),
        "assets_changed": assets_changed,
        "lut_count": lut_count,
        "pose_count": pose_count,
        "anchors_changed": anchors_changed,
        "bg_changed": bg_changed,
        "changed_funcs": changed_funcs,
        "alerts": alerts,
    }, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
