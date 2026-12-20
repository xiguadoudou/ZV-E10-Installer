"""Fixed operations from the installer. No commands are accepted from the UI."""
import hashlib
import json
import os
import re
import secrets

SUPPORTED = {"30110_05.2025031501": "2.02", "30110_06.2026060501": "2.03"}
REMOTE_PLUGIN_TMP = "/tmp/jiritsu/libzve10plugin.so"
PRELOAD_VALUE = "/usr/tool/libmcheckb.so:/log/libzve10plugin.so"
TARGET = "/log/libzve10plugin.so"
STAGED = "/log/.zvp_tmp"
ANCHORS = [
    {"path": "/usr/lib/libNetService.so", "offset": 416440, "hex": "90b595b0"},
    {"path": "/usr/lib/CautionConfig.so", "offset": 14121188, "hex": "20"},
]
EXTRA_STEPS = [{"op": "rm_safe", "path": "/tmp/zvp_boot_guard"}]


def _load_manifest_override():
    global SUPPORTED, REMOTE_PLUGIN_TMP, PRELOAD_VALUE, TARGET, STAGED, ANCHORS, EXTRA_STEPS
    mf_path = os.environ.get("ZVP_MANIFEST_FILE", "")
    if not mf_path or not os.path.isfile(mf_path):
        return
    with open(mf_path, "r", encoding="utf-8") as f:
        mf = json.load(f)
    if mf.get("schema_version") != 1:
        raise RuntimeError("Root 脚本不支持当前清单 schema_version")
    SUPPORTED = dict(mf["firmwares"])
    ANCHORS = list(mf["anchors"])
    inst = mf["install"]
    REMOTE_PLUGIN_TMP = inst["remote_tmp_path"]
    STAGED = inst["staged_path"]
    TARGET = inst["target_path"]
    PRELOAD_VALUE = inst["preload_value"]
    EXTRA_STEPS = list(inst.get("extra_steps", []))


_load_manifest_override()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def require_mount(cam):
    if not cam.ensure_mount():
        raise RuntimeError("相机临时目录不可用，已停止")


def read_firmware(cam):
    require_mount(cam)
    rc, text = cam.sh("cat /version.txt 2>/dev/null", timeout=25.0)
    versions = set(re.findall(r"(?<!\d)30110_\d{2}\.\d{8,14}(?!\d)", text))
    if rc != 0 or len(versions) != 1:
        raise RuntimeError("无法确认唯一的相机固件版本")
    version = versions.pop()
    if version not in SUPPORTED:
        raise RuntimeError(f"不支持固件 {version}，本版仅支持指定的 2.02 / 2.03 固件")
    return version


def precheck(cam):
    version = read_firmware(cam)
    rc, text = cam.sh("grep '^warm[.]mode=' /setting/kemco.txt 2>/dev/null", timeout=25.0)
    values = [s.strip() for s in text.splitlines() if s.strip()]
    if rc != 0 or len(values) != 1 or values[0] not in ("warm.mode=0", "warm.mode=2"):
        value = values[0][:35] if values else "无法读取"
        raise RuntimeError(f"启动设置不符合要求（{value}），仅支持原厂 warm.mode=0 或 warm.mode=2")
    return dict(version=version, label=SUPPORTED[version], warm_mode=values[0][10:])


def _parse_kemco_warm_mode(data):
    if not data or len(data) > 65536:
        raise RuntimeError(f"kemco.txt 长度异常（{len(data)} 字节）")
    marker = b"warm.mode="
    hits = []
    pos = 0
    while True:
        idx = data.find(marker, pos)
        if idx == -1:
            break
        hits.append(idx)
        pos = idx + 1
    if len(hits) != 1:
        raise RuntimeError(f"kemco.txt 中预期恰好 1 处 warm.mode=，实际命中 {len(hits)} 处")
    off = hits[0] + len(marker)
    end = off
    while end < len(data) and data[end:end + 1] not in (b"\r", b"\n", b"\x00"):
        end += 1
    raw_val = data[off:end]
    if raw_val not in (b"0", b"2"):
        raise RuntimeError(f"warm.mode 格式异常（实际={raw_val!r}）")
    return raw_val.decode("ascii"), off


def _patch_kemco_warm_mode(data, target_mode):
    if target_mode not in ("0", "2"):
        raise RuntimeError(f"不允许的 target warm.mode={target_mode!r}")
    cur, off = _parse_kemco_warm_mode(data)
    if cur == target_mode:
        return data
    out = bytearray(data)
    out[off] = ord(target_mode)
    patched = bytes(out)
    if len(patched) != len(data) or sum(1 for a, b in zip(data, patched) if a != b) != 1:
        raise RuntimeError("kemco.txt 1 字节安全修改校验失败")
    if _parse_kemco_warm_mode(patched)[0] != target_mode:
        raise RuntimeError("kemco.txt 二次解析校验失败")
    return patched


def switch_warm_mode(cam, target_mode, check, emit):
    require_mount(cam)
    check()
    tmp_orig = "/tmp/jiritsu/_zvp_kemco_orig.txt"
    tmp_new = "/tmp/jiritsu/_zvp_kemco_new.txt"
    tmp_rb = "/tmp/jiritsu/_zvp_kemco_rb.txt"
    staged = "/setting/.kemco_zvp_tmp"
    remote = "/setting/kemco.txt"
    rc, _ = cam.sh(f"cp {remote} {tmp_orig}", timeout=25.0)
    if rc != 0:
        raise RuntimeError(f"无法读取相机 {remote}（状态 {rc}）")
    try:
        r_rc, orig = cam.read(tmp_orig)
    finally:
        try:
            cam.C().delete_file(tmp_orig)
        except Exception:
            pass
    if r_rc != 1 or not orig:
        raise RuntimeError("拉取 kemco.txt 失败")
    orig_sha = digest(orig)
    state_dir = os.environ.get("ZVP_PRIVATE_STATE", "")
    if state_dir:
        try:
            bak_dir = os.path.join(state_dir, "kemco_backup")
            os.makedirs(bak_dir, exist_ok=True)
            bak_path = os.path.join(bak_dir, f"kemco_orig_{orig_sha[:12]}.txt")
            if not os.path.exists(bak_path):
                with open(bak_path, "wb") as bf:
                    bf.write(orig)
        except Exception:
            pass
    cur, _ = _parse_kemco_warm_mode(orig)
    emit("log", message=f"已备份原厂 kemco.txt（{len(orig)} 字节 · SHA-256 {orig_sha[:12]}…）")
    if cur == target_mode:
        return
    patched = _patch_kemco_warm_mode(orig, target_mode)
    exp_sha = digest(patched)

    def _atomic_write(blob, sha):
        w_rc, _ = cam.write(tmp_new, blob)
        if w_rc != 1:
            raise RuntimeError(f"上传 kemco.txt 暂存失败（rc={w_rc}）")
        rb_rc, rb = cam.read(tmp_new)
        if rb_rc != 1 or digest(rb) != sha:
            raise RuntimeError("kemco.txt 暂存回读 SHA-256 不一致，未替换原文件")
        _steps(cam, [
            ("kcopy", "写入 kemco 临时副本", f"cp {tmp_new} {staged}"),
            ("kchmod", "设置 kemco 权限", f"chmod 0644 {staged}"),
            ("kmv", "替换 /setting/kemco.txt", f"mv -f {staged} {remote}"),
            ("ksync", "同步 kemco.txt", "sync"),
        ], emit, 65.0)

    try:
        emit("log", message=f"正在精确修改 1 字节（warm.mode={cur} -> {target_mode} · SHA-256 {exp_sha[:12]}…）")
        _atomic_write(patched, exp_sha)
        check()
        rc2, _ = cam.sh(f"cp {remote} {tmp_rb}", timeout=25.0)
        if rc2 != 0:
            raise RuntimeError(f"替换后无法回读 {remote}（状态 {rc2}）")
        r2, readback = cam.read(tmp_rb)
        rb_sha = digest(readback) if r2 == 1 and readback else ""
        rb_mode = None
        if readback:
            try:
                rb_mode, _ = _parse_kemco_warm_mode(readback)
            except Exception:
                rb_mode = None
        if rb_sha != exp_sha or rb_mode != target_mode:
            emit("warning", message="kemco.txt 回读不一致，正在尝试自动回滚原厂备份")
            try:
                _atomic_write(orig, orig_sha)
            except Exception:
                pass
            raise RuntimeError("kemco.txt 回读校验不一致，已尝试回滚备份，请保留日志核实")
        emit("log", message=f"kemco.txt 已安全切换为 warm.mode={target_mode} 且全文 SHA-256 回读一致")
    finally:
        for p in (tmp_new, tmp_rb):
            try:
                cam.C().delete_file(p)
            except Exception:
                pass


TOOLS = {"sha": "sha256sum", "bbsha": "busybox sha256sum",
         "cmp": "cmp", "bbcmp": "busybox cmp"}


def _parse(out, token, keys, label):
    fields = {}
    for line in out.splitlines():
        if not line.strip():
            continue
        if not line.startswith(token + "/"):
            raise RuntimeError(label + "返回了无法核对的额外内容")
        key, sep, value = line[len(token)+1:].partition("=")
        if not sep or key in fields or key not in keys:
            raise RuntimeError(label + "返回了重复或异常字段")
        fields[key] = value
    if set(fields) != set(keys):
        raise RuntimeError(label + "缺少本次结果")
    return fields


def _sha(value):
    # Return codes are captured immediately after command substitution.
    match = re.fullmatch(r"0:([a-fA-F0-9]{64})[ \t]+[^ \t\r\n]+", value)
    return match[1].lower() if match else ""


def _hash_line(token, key, applet, path):
    return f'h=$({applet} {path} 2>/dev/null); echo {token}/{key}=$?:"$h"'


def _probe(cam, emit):
    """Exercise each candidate instead of assuming its presence from a name."""
    token = secrets.token_hex(12)
    lines = [f"echo {token}/probe=1"]
    keys = {"probe", "end"}
    for key, tool in TOOLS.items():
        keys.add(key)
        if key.endswith("sha"):
            lines.append(_hash_line(token, key, tool, "/dev/null"))
        else:
            keys.add(key + "diff")
            lines += [f"{tool} /version.txt /version.txt >/dev/null 2>&1; echo {token}/{key}=$?",
                      f"{tool} /version.txt /dev/null >/dev/null 2>&1; echo {token}/{key}diff=$?"]
    lines.append(f"echo {token}/end=1")
    rc, out = cam.sh("\n".join(lines), timeout=35.0)
    if rc:
        raise RuntimeError(f"检查相机文件工具失败（状态 {rc}）")
    fields = _parse(out, token, keys, "工具检查")
    if fields["probe"] != "1" or fields["end"] != "1":
        raise RuntimeError("工具检查未完整返回")
    passed = []
    for key, tool in TOOLS.items():
        if key.endswith("sha"):
            ok = _sha(fields[key]) == digest(b"")
        else:
            ok = fields[key] == "0" and fields[key+"diff"] == "1"
        if ok:
            passed.append(tool)
    emit("log", message="相机校验工具通过实测 · " + ("、".join(passed) or "无"))
    return passed


def select_tool(cam, emit):
    tools = _probe(cam, emit)
    if not tools:
        raise RuntimeError("相机没有通过测试的 SHA-256 或逐字节比对工具，未上传插件")
    emit("log", message="本次文件校验使用 " + tools[0])
    return tools[0]


def _settings(token):
    return [
        f'v=$(cat /setting/mode/dmode 2>/dev/null) || v=UNKNOWN; echo {token}/mode="$v"',
        f'v=$(cat /setting/mode/preload 2>/dev/null) || v=UNKNOWN; echo {token}/preload="$v"',
        f'v=$(grep "^warm[.]mode=" /setting/kemco.txt 2>/dev/null) || v=UNKNOWN; echo {token}/warm="$v"'
    ]


def inspect_state(cam, emit, check=lambda: None):
    """Separate session. Never call install, change settings, or remove leftover files."""
    version = read_firmware(cam)
    check()
    tools = _probe(cam, emit)
    check()
    return _read_state(cam, emit, version, tools[0] if tools else None)


def verify_firmware_anchors(cam, emit):
    """Verify stock baseline bytes declared in manifest anchors."""
    require_mount(cam)
    tmp = "/tmp/jiritsu/_zvp_slices.bin"
    expected = b"".join(bytes.fromhex(a["hex"]) for a in ANCHORS)
    dd_seq = "; ".join(
        f"dd if={a['path']} bs=1 skip={int(a['offset'])} count={len(bytes.fromhex(a['hex']))} 2>/dev/null"
        for a in ANCHORS
    )
    rc, _ = cam.sh(f"({dd_seq}) > {tmp}", timeout=35.0)
    if rc != 0:
        raise RuntimeError(f"无法读取原厂固件基线字节（状态 {rc}），已停止")
    try:
        r_rc, raw = cam.read(tmp)
    finally:
        try:
            cam.C().delete_file(tmp)
        except Exception:
            pass
    if r_rc != 1 or raw != expected:
        got = raw.hex() if isinstance(raw, (bytes, bytearray)) else ""
        raise RuntimeError(f"固件原厂基线字节校验未通过（实收 {got}），禁止安装")
    emit("log", message=f"原厂固件字节锚点校验通过（{expected.hex()}）")


def preflight(cam, emit, check):
    """Read the current status on the original link, using its verified tool."""
    info = precheck(cam)
    check()
    verify_firmware_anchors(cam, emit)
    check()
    method = select_tool(cam, emit)
    check()
    state = _read_state(cam, emit, info["version"], method, require_warm=True)
    check()
    # Only the four structured fields go to ready. Never merge the old
    # file's digest into the install result or the expected release digest.
    status = {k: state[k] for k in ("target", "target_sha256", "configured", "firmware")}
    return info, method, status


def _read_state(cam, emit, version, method, require_warm=False):
    token = secrets.token_hex(12)
    lines = [f"echo {token}/inspect=1", *_settings(token)]
    keys = {"inspect", "mode", "preload", "warm", "target", "temp", "end"}
    sha = method if method in ("sha256sum", "busybox sha256sum") else None
    for name, path in [("target", TARGET), ("temp", STAGED)]:
        lines += [
            f"if [ -f {path} ]; then echo {token}/{name}=file; "
            f"elif [ -d /log ] && [ -r /log ] && [ -x /log ] && [ ! -e {path} ]; "
            f"then echo {token}/{name}=absent; else echo {token}/{name}=unknown; fi"
        ]
        if sha:
            keys.add(name+"sha")
            lines.append(_hash_line(token, name+"sha", sha, path))
    lines.append(f"echo {token}/end=1")
    rc, out = cam.sh("\n".join(lines), timeout=65.0)
    if rc:
        raise RuntimeError(f"读取相机安装状态失败（状态 {rc}）")
    data = _parse(out, token, keys, "安装状态")
    if data["inspect"] != "1" or data["end"] != "1":
        raise RuntimeError("相机状态未完整返回")
    if require_warm and data["warm"] not in ("warm.mode=0", "warm.mode=2"):
        raise RuntimeError("预检期间启动设置发生变化或无法核实，未上传插件")
    states = {"file": "存在", "absent": "未发现", "unknown": "无法确认"}
    results = {}
    for name, title in [("target", "目标文件"), ("temp", "临时副本")]:
        if data[name] not in states:
            raise RuntimeError(title + "状态字段无效，请保留日志")
        val = _sha(data.get(name+"sha", ""))
        if val and data[name] != "file":
            raise RuntimeError(title + "状态与摘要矛盾，请保留日志")
        results[name] = val
        if val:
            emit("log", message=title+" SHA-256 "+val)
        elif data[name] == "file":
            emit("log", message=title+"存在，未取得 SHA-256")
    mode = data["mode"] if data["mode"] in ("3p", "3") else "其他或未读到"
    warm = data["warm"][10:] if data["warm"] in ("warm.mode=0", "warm.mode=2") else "其他或未读到"
    config = data["preload"]
    preload = ("匹配" if config == PRELOAD_VALUE else "未读到" if config == "UNKNOWN" else "不匹配")
    if mode == "3" or config not in ("UNKNOWN", PRELOAD_VALUE):
        configured = False
    elif mode == "3p" and config == PRELOAD_VALUE:
        configured = True
    else:
        configured = None
    target = states[data["target"]]
    temp = states[data["temp"]]
    message = (f"固件 {SUPPORTED[version]} · 目标文件{target} · 临时副本{temp}\n"
               f"dmode={mode} · warm.mode={warm} · 加载配置{preload}")
    if data["target"] == "absent" and (mode == "3p" or config == PRELOAD_VALUE):
        message += "\n加载设置与目标文件不一致，请勿重复安装"
    elif data["target"] == "absent" and data["temp"] == "file":
        message += "\n只发现临时副本，未确认文件替换完成"
    elif data["target"] == "file":
        message += "\n文件存在，无法据此确定插件已运行"
    return dict(message=message, sha256=results["target"], target=data["target"],
                target_sha256=results["target"], configured=configured, firmware=SUPPORTED[version])


def _steps(cam, steps, emit, timeout):
    """Record the last confirmed step of a single guarded command chain."""
    token = secrets.token_hex(12)
    cmd = " && ".join(f"{op} && echo {token}/{key}" for key, _, op in steps)
    code, out = cam.sh(cmd, timeout=timeout)
    markers = [v for v in out.splitlines() if v.startswith(token+"/")]
    expected = [token+"/"+key for key, _, _ in steps]
    if markers != expected[:len(markers)]:
        raise RuntimeError("安装步骤返回了乱序或重复的确认，请保留日志")
    for _, title, _ in steps[:len(markers)]:
        emit("log", message=title+"完成")
    if code or markers != expected:
        label = steps[len(markers)][1] if len(markers) < len(steps) else "安装步骤返回"
        raise RuntimeError(f"{label}未确认（状态 {code}），请保留日志核实")


def _verify_file(cam, method, path, expected, size, final=False):
    if method not in TOOLS.values() or path not in (STAGED, TARGET):
        raise RuntimeError("校验选项无效")
    token = secrets.token_hex(12)
    label = "最终校验" if final else "临时副本校验"
    lines = [f"echo {token}/verify=1"]
    keys = {"verify", "size", "content", "end"}
    if final:
        lines += _settings(token)
        keys.update(("mode", "preload", "warm"))
    # A full hash or byte-for-byte comparison verifies length as well. Where
    # available, cross-check wc independently. A reported bad size always fails.
    lines.append(f'v=$(wc -c 2>/dev/null < {path} || busybox wc -c 2>/dev/null < {path}) || v=NA; '
                 f'echo {token}/size="$v"')
    if method.endswith("sha256sum"):
        lines.append(_hash_line(token, "content", method, path))
    else:
        lines.append(f"{method} {REMOTE_PLUGIN_TMP} {path} >/dev/null 2>&1; echo {token}/content=$?")
    lines.append(f"echo {token}/end=1")
    code, out = cam.sh("\n".join(lines), timeout=65.0)
    if code:
        raise RuntimeError(f"{label}未完成（状态 {code}）")
    fields = _parse(out, token, keys, label)
    if fields["verify"] != "1" or fields["end"] != "1":
        raise RuntimeError(label + "未完整返回")
    if fields["size"].strip() not in ("NA", str(size)):
        raise RuntimeError(label + "未通过，文件长度不符")
    if method.endswith("sha256sum"):
        ok = _sha(fields["content"]) == expected
    else:
        ok = fields["content"] == "0"
    if not ok:
        raise RuntimeError(f"{label}未通过，{method} 未能确认内容一致")
    if final:
        for key, wanted in {"mode":"3p", "preload":PRELOAD_VALUE, "warm":"warm.mode=0"}.items():
            if fields[key] != wanted:
                raise RuntimeError("最终校验未通过，检查项 " + key)


def install(cam, blob, expected, check, emit, method, warm_mode="0"):
    """One attempt. The caller must enforce a live session and a user confirmation."""
    if not blob or digest(blob) != expected:
        raise RuntimeError("插件内容与本次发布摘要不符")
    if method not in TOOLS.values():
        raise RuntimeError("未选择可用的校验工具")
    require_mount(cam)
    check()
    if warm_mode == "2":
        emit("phase", stage="install", message="正在安全切换冷启动（warm.mode=2 → 0，仅改 1 字节）")
        switch_warm_mode(cam, "0", check, emit)
    emit("phase", stage="upload", message=f"上传插件 · {len(blob):,} 字节")
    resp, _ = cam.write(REMOTE_PLUGIN_TMP, blob)
    if resp != 1:
        raise RuntimeError(f"上传未确认（resp={resp}）")
    emit("phase", stage="readback", message="回读上传内容，核对 SHA-256")
    check()
    rc, uploaded = cam.read(REMOTE_PLUGIN_TMP)
    if rc != 1 or not uploaded or digest(uploaded) != expected:
        raise RuntimeError("暂存文件回读不一致，未替换插件")
    emit("uploaded", size=len(blob), sha256=expected)
    check()
    emit("phase", stage="install", message="准备临时副本，校验通过后才替换插件")
    _steps(cam, [
        ("copy", "复制到临时文件", f"cp {REMOTE_PLUGIN_TMP} {STAGED}"),
        ("chmod", "设置临时文件权限", f"chmod 0755 {STAGED}")
    ], emit, 65.0)
    check()
    _verify_file(cam, method, STAGED, expected, len(blob))
    emit("log", message="临时副本校验通过 · " + method)
    check()
    commit = [("moved", "替换目标文件", f"mv -f {STAGED} {TARGET}")]
    for idx, step in enumerate(EXTRA_STEPS):
        op, p = step["op"], step["path"]
        if op == "rm_safe":
            commit.append((f"extra{idx}", f"执行清单步骤（{op}）", f"rm -f {p}"))
        elif op == "mkdir":
            commit.append((f"extra{idx}", f"执行清单步骤（{op}）", f"mkdir -p {p}"))
        elif op == "chmod_0755":
            commit.append((f"extra{idx}", f"执行清单步骤（{op}）", f"chmod 0755 {p}"))
        else:
            raise RuntimeError(f"不支持的清单动作：{op}")
    commit += [
        ("synced", "文件同步", "sync"),
        ("installed", "应用加载配置", f"change_mode.sh p {PRELOAD_VALUE}"),
    ]
    _steps(cam, commit, emit, 95.0)
    if warm_mode == "2":
        cam.sh("if [ -e /sys/power/image_drop ]; then echo 1 > /sys/power/image_drop && sync; fi", timeout=25.0)
        emit("log", message="已发送 WBI 快照清除请求（/sys/power/image_drop）")
    emit("installed")
    check()
    emit("phase", stage="verify", message="核对目标文件、启动模式和加载配置")
    _verify_file(cam, method, TARGET, expected, len(blob), final=True)
    check()
    emit("verified", size=len(blob), sha256=expected)
