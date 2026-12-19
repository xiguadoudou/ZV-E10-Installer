#!/usr/bin/env python3
"""
Checks upstream `nolan2628/ZVE10-Plugin` for:
  1. New official Releases (updates `plugin_releases.csv` + `latest_observed_plugin`).
  2. Changes to firmware baseline byte anchors / boot_guard path in `probe_zve10_runtime.py`.
  3. Structural changes to `cmd_check` / `cmd_stage_tmp` / `cmd_enable_preload` / `cmd_disable_preload`
     or a new major release (>= v2.0), which require human review via PR/Issue.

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
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
MANIFEST_PATH = ROOT / "manifest.json"
DEFAULT_MANIFEST_PATH = ROOT / "app" / "src" / "main" / "assets" / "default_manifest.json"
CATALOG_CSV_PATH = ROOT / "app" / "src" / "main" / "res" / "raw" / "plugin_releases.csv"

UPSTREAM_RELEASE_API = "https://api.github.com/repos/nolan2628/ZVE10-Plugin/releases/latest"
UPSTREAM_PROBE_URL = "https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/tools/probe_zve10_runtime.py"

ASSET_PATTERN = re.compile(r"^libzve10plugin-(full|lite)-(zh|en|vi|ja|th)\.so$")
SEMVER_PATTERN = re.compile(r"^[vV]?(\d+)\.(\d+)(?:\.(\d+))?")
TRACKED_FUNCS = ("cmd_check", "cmd_stage_tmp", "cmd_enable_preload", "cmd_disable_preload")


def http_get(url: str, accept: str = "*/*") -> str:
    headers = {"User-Agent": "ZVE10-Installer-Sync/1.0", "Accept": accept}
    token = os.environ.get("GITHUB_TOKEN", "").strip()
    if token and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read().decode("utf-8")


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


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="Compare only; do not modify files")
    parser.add_argument("--github-output", type=pathlib.Path, help="Optional GITHUB_OUTPUT path")
    parser.add_argument("--report-file", type=pathlib.Path, help="Optional Markdown report output path")
    args = parser.parse_args()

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
    elif added_csv or tag_changed:
        action = "safe_auto"
    else:
        action = "none"

    if not args.dry_run and action in ("safe_auto", "pr_review"):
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
        f"## 上游 `nolan2628/ZVE10-Plugin` 同步巡检报告（`{tag}`）",
        "",
        f"- **判定级别**：`{action}`",
        f"- **上游最新版本**：`{tag}`（安装器当前放行 `v{supported_major}.x`）",
        f"- **新增版本识别记录**：`{len(added_csv)}` 条",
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

    print(json.dumps({
        "action": action,
        "tag": tag,
        "added_csv": len(added_csv),
        "anchors_changed": anchors_changed,
        "bg_changed": bg_changed,
        "changed_funcs": changed_funcs,
        "alerts": alerts,
    }, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
