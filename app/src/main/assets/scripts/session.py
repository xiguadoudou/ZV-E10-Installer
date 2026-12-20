#!/usr/bin/env python3
"""Single-owner Android session. A mode transition may re-enumerate USB only
before ready. No transition, driver detach or automatic reconnect after ready.
"""
import json
import math
import os
from pathlib import Path
import secrets
import select
import subprocess
import sys
import time

from usb_host import UsbHost, StorageRules, HostError, MSC, SERVICE
from installer_checks import preflight, install, digest, inspect_state


class Cancelled(Exception):
    pass


def diagnostic(exc):
    parts = []
    while exc and len(parts) < 4:
        s = str(exc).strip()
        label = type(exc).__name__
        for name in ("backend_error_code", "errno"):
            val = getattr(exc, name, None)
            if val is not None:
                label += f" {name}={val}"
        parts.append(f"{label} {s}".strip())
        exc = exc.__cause__ or exc.__context__
    return " / ".join(parts)[:450]


def read_command(timeout):
    readable, _, _ = select.select([sys.stdin], [], [], max(0,timeout))
    if not readable:
        return None
    line = sys.stdin.readline(128)
    if not line or line.strip() == "EXIT":
        raise Cancelled()
    return line.strip()


def pause(timeout):
    if read_command(timeout) is not None:
        raise HostError("会话尚未就绪，拒绝提前发送的操作")


def load_download(path, expected):
    maximum = 12 * 1024 * 1024
    with Path(path).open("rb") as stream:
        blob = stream.read(maximum + 1)
    if not 52 <= len(blob) <= maximum or digest(blob) != expected:
        raise HostError("插件文件的大小或 SHA-256 不符，未开始 USB 操作")
    return blob


def primer(target):
    # Only the old enumeration is handled by a separate process. Never start
    # another process to inspect SERVICE after it becomes available.
    result = subprocess.run(
        [sys.executable, str(Path(__file__).with_name("primer.py")),
         target.port, str(target.bus), str(target.address)],
        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        timeout=65, text=True, errors="replace", check=False)
    if result.returncode or "PRIMER_AUTH_DONE" not in result.stdout.splitlines():
        raise HostError("初始 USB 切换失败 " + result.stdout[-400:].strip())
    return result.stdout


class Link:
    """Thin adapter around the pinned upstream host. It owns exactly one device."""
    def __init__(self, host, target, emit):
        self.host, self.target, self.emit = host, target, emit
        self.cam = self.dev = self.conn = None
        self.identity = None
        self.writing = False

    def open(self):
        import cam
        import jiritsu_lib as J
        import usb.util
        self.cam, self.J = cam, J
        self.host.prepare(self.target)
        self.identity = self.host.identity(self.target)
        dev = J.find(J.SVC_PID)
        if dev is None:
            raise HostError("系统已发现 0336，但本进程未能打开对应设备。请保留 USB 日志")
        self.target.validate(dev)
        self.dev = dev
        # Explicitly claim interface zero before any service traffic. PyUSB's
        # resource manager associates this claim with this exact device handle.
        usb.util.claim_interface(dev, 0)
        self.host.verify(self.target, claimed=True)
        if self.host.identity(self.target) != self.identity:
            raise HostError("建立连接期间 USB 节点已替换")
        # Pin upstream selection to the checked bus/address. No fallback to MSC.
        original_find = J.find
        try:
            J.find = lambda pid: dev if pid == J.SVC_PID else None
            self.conn = J.connect(timeout=30, verbose=False)
        finally:
            J.find = original_find
        if self.conn is None:
            raise HostError("未建立服务连接")
        cam._conn = self.conn
        timeout = int(os.environ["CAM_USB_TIMEOUT"])
        if dev.default_timeout != timeout:
            raise HostError("USB 默认超时和配置不一致，停止本次会话")
        # This APK never asks the upstream CLI to switch devices or reconnect
        # in the middle of an operation. A lost acknowledgment is not a retry.
        def reject_reconnect(*args, **kwargs):
            raise HostError("连续读取结果异常，已禁止在原操作中切换或重连相机")
        cam._reconnect = reject_reconnect
        prior_deploy = cam.deploy_payload
        prior_pkt = self.conn.pkt

        def one_deploy(pad=0):
            if pad and self.writing:
                # Upstream's poll loop can submit a shell job again if slow.
                # During installation only keep waiting for the original job.
                self.emit("log", message="尚未收到结果，继续等候，不重发写入")
                return None
            return prior_deploy(pad)

        def bounded_pkt(pfunc, data, retries=2, delay=0.6):
            return prior_pkt(pfunc, data, retries=0 if self.writing else retries, delay=delay)
        cam.deploy_payload = one_deploy
        self.conn.pkt = bounded_pkt
        self.check(active=True)
        self.emit("connected", message=f"服务接口已占用 · 默认传输超时 {timeout} ms",
                  pid=self.target.pid, port=self.target.port, address=self.target.address,
                  timeout=timeout)

    def check(self, active=False):
        if self.conn is None or self.cam._conn is not self.conn:
            raise HostError("原 USB 会话已失效")
        self.verify_owner()
        if active:
            if not self.J.health(self.conn):
                raise HostError("原连接未通过状态检查，未重新认证")
            self.verify_owner()

    def verify_owner(self):
        self.host.verify(self.target, claimed=True)
        if self.identity != self.host.identity(self.target):
            raise HostError("检测到 USB 节点重新创建，已停止使用原连接")

    def close(self):
        if self.cam and self.conn is not None:
            self.cam._release(wait_msc=False)
        if self.dev is not None:
            import usb.util
            usb.util.dispose_resources(self.dev)


class Session:
    def __init__(self, host, plugin, expected, emit, reader=read_command,
                 clock=time.monotonic, link_factory=Link, switch=primer):
        self.host, self.plugin, self.expected, self.emit = host, plugin, expected, emit
        self.reader, self.clock = reader, clock
        self.link_factory, self.switch = link_factory, switch
        self.stage = "prepare"
        self.confirmed = False
        self.link = None

    def phase(self, name, message):
        self.stage = name
        self.emit("phase", stage=name, message=message)

    def wait(self, seconds, action=None):
        deadline = self.clock() + seconds
        last = None
        while True:
            left = deadline - self.clock()
            if left <= 0:
                if action:
                    raise HostError("等待确认已到期，未开始写入")
                return
            self.link.check()
            remaining = math.ceil(left)
            if remaining != last:
                last = remaining
                self.emit("tick", seconds=remaining)
            command = self.reader(min(1.0, left))
            if command is None:
                continue
            if not action or command != action or self.clock() >= deadline:
                raise HostError("操作已过期或与当前会话不匹配，未开始写入")
            self.link.check(active=True)
            return

    def run(self, test_link, inspect=False):
        self.phase("waiting", "现在可以连接相机。请使用数据线，保持 App 在前台")
        target = self.host.wait(120)
        self.check_cancel()
        if target.pid == MSC:
            # Do this before paying for a second interpreter and its imports.
            # The primer rechecks the address and driver immediately before use.
            self.host.prepare(target)
            self.phase("transition", "准备切换相机 USB 模式，切换时短暂消失属正常现象")
            result = self.switch(target)
            for line in result.splitlines():
                if "释放相机接口" in line:
                    self.emit("log", message=line)
            target = self.host.wait(30, port=target.port)
            self.check_cancel()
        if target.pid != SERVICE:
            raise HostError("USB 模式不正确")
        self.phase("connect", "正在核对并连接同一端口的相机")
        self.host.prepare(target)
        self.link = self.link_factory(self.host, target, self.emit)
        self.link.open()
        self.check_cancel()
        if inspect:
            self.phase("inspect", "检查相机上的插件文件和启动配置，不安装插件")
            self.link.check()
            state = inspect_state(self.link.cam, self.emit, self.link.check)
            self.link.check()
            self.check_cancel()
            self.emit("inspection", **state)
            return None
        if test_link:
            self.phase("testing", "正在测试原连接是否能保持 30 秒。此步骤不安装插件")
            self.wait(30)
            self.link.check(active=True)
            self.stage = "tested"
            self.emit("tested", message="30 秒连接测试通过。可保持此连接继续，或结束测试")
            self.wait(600, "CHECK")
        self.phase("precheck", "核对固件、启动设置和相机上的插件状态")
        self.check_cancel()
        self.link.check()
        info, method, status = preflight(self.link.cam, self.emit, self.link.check)
        self.check_cancel()
        nonce = secrets.token_hex(16)
        self.stage = "ready"
        self.emit("ready", token=nonce, **info, **status)
        self.wait(600, "FLASH "+nonce)
        blob = self.plugin
        if digest(blob) != self.expected:
            raise HostError("插件摘要变化，已停止")
        self.link.check()
        self.confirmed = True
        self.link.writing = True
        self.stage = "flash"
        install(self.link.cam, blob, self.expected, self.link.check, self.emit, method, warm_mode=info.get("warm_mode", "0"))
        return info

    def check_cancel(self):
        if self.reader(0) is not None:
            raise HostError("还未获得确认条件，已停止")


def main():
    import fcntl
    repo = Path(os.environ["ZVP_REPO_DIR"])
    state = Path(os.environ["ZVP_PRIVATE_STATE"])
    sys.path.insert(0, str(repo/"third_party"/"camtool"))
    expected = os.environ.get("ZVP_EXPECTED_SHA256", "")
    started = time.monotonic()
    active_stage = "prepare"
    broken_pipe = False

    def emit(event, **fields):
        nonlocal active_stage, broken_pipe
        if event == "phase":
            active_stage = fields["stage"]
        if broken_pipe:
            return
        msg = dict(event=event, ms=round((time.monotonic()-started)*1000), **fields)
        try:
            print("ZVP:"+json.dumps(msg, ensure_ascii=True), flush=True)
        except BrokenPipeError:
            broken_pipe = True

    host = UsbHost(emit, pause=pause)
    rules = StorageRules(state, emit)
    session = Session(host, b"", expected, emit)
    locked, error, outcome, cancelled = False, None, None, False
    lock = None
    try:
        lock = (state/"session.lock").open("a")
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise HostError("另一个连接仍在运行，请等待它正常结束")
        locked = True
        rules.restore()
        if sys.argv[1:] not in ([], ["--test"], ["--restore"], ["--inspect"]):
            raise HostError("未知运行选项")
        if sys.argv[1:] == ["--inspect"]:
            rules.enable()
            session.run(False, inspect=True)
        elif sys.argv[1:] != ["--restore"]:
            session.plugin = load_download(os.environ["ZVP_PLUGIN_FILE"], expected)
            emit("log", message="已在 USB 进程中独立核对本次使用的插件")
            rules.enable()
            outcome = session.run(sys.argv[1:] == ["--test"])
    except Cancelled:
        cancelled = True
    except (Exception, SystemExit) as exc:
        error = diagnostic(exc)
        if locked and sys.argv[1:] != ["--restore"]:
            try:
                emit("warning", message="异常时 USB 状态 · " + host.describe())
            except Exception as detail:
                emit("warning", message="无法读取异常时 USB 状态 · " + diagnostic(detail))
    finally:
        try:
            if session.link:
                session.link.close()
        except Exception as exc:
            emit("warning", message="USB 释放提示 " + diagnostic(exc))
        if locked:
            try:
                rules.restore()
            except Exception as exc:
                emit("restore_failed", message="恢复手机原设置失败 " + diagnostic(exc))
        if lock:
            lock.close()
    if error:
        emit("error", phase=active_stage, message=error, uncertain=session.confirmed)
    elif outcome:
        emit("done", sha256=expected, **outcome)
    emit("closed", cancelled=cancelled)
    return 1 if error else 0


if __name__ == "__main__":
    sys.exit(main())
