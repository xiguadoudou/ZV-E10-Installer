"""Android host only. No camera commands or protocol code in this module."""
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import time

MSC, SERVICE, OTHER = "0d95", "0336", "0994"
TARGETS = (MSC, SERVICE)
USB = Path("/sys/bus/usb/devices")
QUIRKS = (Path("/sys/module/usb_storage/parameters/quirks"),
          Path("/sys/module/usb-storage/parameters/quirks"))
PORT = re.compile(r"\d+-\d+(?:\.\d+)*")


class HostError(RuntimeError):
    pass


def read(p):
    return p.read_text(encoding="ascii").strip()


def write_sysfs(p, value):
    # Empty sysfs writes have no effect. A single newline restores a blank list.
    raw = (value or "\n").encode("ascii")
    with p.open("wb", buffering=0) as f:
        if f.write(raw) != len(raw):
            raise HostError("系统没有完整接收 USB 设置")


def rule_key(entry):
    m = re.fullmatch(r"([a-fA-F0-9]{1,4}):([a-fA-F0-9]{1,4}):([a-zA-Z]*)", entry)
    if not m or int(m[1], 16) != 0x054c:
        return None
    return m[2].lower().zfill(4)


def with_ignore(original):
    # The kernel stops at the first VID:PID match. Keep unrelated flags and order.
    items = original.split(",") if original else []
    for pid in TARGETS:
        for pos, item in enumerate(items):
            if rule_key(item) == pid:
                if "i" not in item.split(":")[2].lower():
                    items[pos] = item + "i"
                break
        else:
            items.append("054c:" + pid + ":i")
    return ",".join(items)


def covered(rules):
    return all("i" in next((s.split(":")[2].lower() for s in rules.split(",")
                            if rule_key(s) == pid), "") for pid in TARGETS)


class StorageRules:
    """Journal a reversible, compare-before-restore change in root-private storage."""
    def __init__(self, folder, emit, paths=QUIRKS):
        self.saved = Path(folder) / "usb_rules.json"
        self.paths, self.emit = paths, emit
        self.active = False

    def restore(self):
        if not self.saved.exists():
            return
        data = json.loads(self.saved.read_text(encoding="utf8"))
        original, applied = data["original"], data["applied"]
        if with_ignore(original) != applied:
            raise HostError("USB 规则备份校验失败，保持系统设置")
        # Never take a write destination from the journal.
        f = next((p for p in self.paths if p.is_file()), None)
        if f is None:
            raise HostError("找不到目标 USB 存储参数，未能恢复设置")
        current = read(f)
        if current != original:
            if current != applied:
                raise HostError("USB 规则已被其他组件修改，未覆盖。请检查手机的 USB 存储设置")
            write_sysfs(f, original)
            if read(f) != original:
                raise HostError("手机 USB 存储参数未恢复，请检查系统设置")
        self.saved.unlink()
        self.emit("log", message="已恢复手机原有的 USB 存储设置")

    def enable(self):
        self.restore()
        for f in self.paths:
            try:
                if not f.is_file():
                    continue
                original = read(f)
                if covered(original):
                    self.active = True
                    break
                applied = with_ignore(original)
                if len(applied) >= 128 or "\n" in original:
                    continue
                tmp = self.saved.with_suffix(".tmp")
                with tmp.open("w", encoding="utf8") as out:
                    json.dump(dict(original=original, applied=applied), out)
                    out.flush()
                    os.fsync(out.fileno())
                os.replace(tmp, self.saved)
                if read(f) != original:
                    self.saved.unlink()
                    raise HostError("准备期间系统 USB 设置发生变化，已停止")
                write_sysfs(f, applied)
                actual = read(f)
                if actual != applied or not covered(actual):
                    raise HostError("两种 USB 模式的忽略规则校验失败")
                self.active = True
                break
            except OSError as exc:
                self.emit("warning", message=f"USB 存储参数不可用 ({exc.errno})")
                self.restore()
        if self.active:
            self.emit("log", message="已核对两种模式的存储忽略规则，还将检查实际接口归属")
        else:
            self.emit("warning", message="系统不支持临时忽略规则，将逐个检查目标相机接口。不会弹出磁盘")


@dataclass(frozen=True)
class Camera:
    port: str
    pid: str
    bus: int
    address: int

    def label(self):
        return f"{self.port} · 054c:{self.pid} · {self.bus:03d}/{self.address:03d}"

    def validate(self, dev):
        if (dev.idVendor, dev.idProduct, dev.bus, dev.address) != (
                0x054c, int(self.pid, 16), self.bus, self.address):
            raise HostError("libusb 和系统设备地址不一致，已停止")


class UsbHost:
    def __init__(self, emit, devices=USB, drivers=Path("/sys/bus/usb/drivers"),
                 blocks=Path("/sys/class/block"), usbfs=Path("/dev/bus/usb"),
                 clock=time.monotonic, pause=time.sleep):
        self.devices, self.drivers, self.blocks, self.usbfs = devices, drivers, blocks, usbfs
        self.emit, self.clock, self.pause = emit, clock, pause
        self.last = None

    def scan(self):
        found = []
        for path in self.devices.iterdir():
            if not PORT.fullmatch(path.name):
                continue
            try:
                if read(path/"idVendor").lower() != "054c":
                    continue
                pid = read(path/"idProduct").lower()
                if pid not in (*TARGETS, OTHER):
                    continue
                found.append(Camera(path.name, pid, int(read(path/"busnum")), int(read(path/"devnum"))))
            except (FileNotFoundError, NotADirectoryError, ValueError):
                continue  # Partial entries during USB enumeration.
        candidates = [c for c in found if c.pid in TARGETS]
        if len(candidates) > 1:
            raise HostError("发现多台候选相机，未选择或解绑任何设备。请只连接一台目标相机")
        return candidates[0] if candidates else (found[0] if found else None)

    def node(self, cam):
        return self.usbfs / f"{cam.bus:03d}" / f"{cam.address:03d}"

    def identity(self, cam):
        # Same VID, PID and address are possible after a disconnect. Compare
        # live filesystem objects as a second check. Keep the original libusb
        # handle as the authority; a new node is never opened during a job.
        interface = self.interface(cam)
        if interface is None:
            raise HostError("原相机接口已消失")
        stats = [p.stat() for p in (self.node(cam), self.devices/cam.port, interface)]
        return tuple((st.st_dev, st.st_ino, st.st_rdev) for st in stats)

    def describe(self):
        cam = self.scan()
        if not cam:
            return "未检测到目标相机"
        node = "节点可见" if self.node(cam).exists() else "节点消失"
        return f"{cam.label()} · {self.owner(cam)} · {node}"

    def interface(self, cam):
        # Match interface number 0 in the active configuration only.
        matches = []
        for it in self.devices.glob(cam.port+":*"):
            if re.fullmatch(re.escape(cam.port) + r":\d+\.0", it.name) and it.is_dir():
                matches.append(it)
        if len(matches) > 1:
            raise HostError("目标接口不唯一，已停止")
        return matches[0] if matches else None

    def owner(self, cam):
        it = self.interface(cam)
        if it is None:
            return "missing"
        try:
            return Path(os.readlink(it/"driver")).name
        except FileNotFoundError:
            return "free" if it.is_dir() else "missing"

    def wait(self, timeout, port=None):
        deadline = self.clock() + timeout
        while self.clock() < deadline:
            cam = self.scan()
            if cam and port and cam.port != port and cam.pid in TARGETS:
                raise HostError("切换期间目标 USB 端口发生变化，已停止")
            driver = self.owner(cam) if cam else "missing"
            if self.last != (cam, driver):
                self.last = (cam, driver)
                self.emit("usb", message=(f"{cam.label()} · {driver}" if cam else "等待 USB 重新枚举"),
                          pid=cam.pid if cam else "", driver=driver)
            if (cam and cam.pid in TARGETS and (not port or cam.pid == SERVICE)
                    and self.node(cam).exists() and driver != "missing"):
                return cam
            self.pause(0.12 if port else 0.25)
        if self.last and self.last[0] and self.last[0].pid == OTHER:
            raise HostError("检测到 0994，请检查相机的大容量存储设置")
        if port:
            raise HostError("同一端口没有就绪的服务接口。若相机仍在数据模式，可保持连接重新检测")
        raise HostError("未找到就绪的 ZV-E10 接口，请检查 OTG、供电和大容量存储设置")

    def verify(self, expected, claimed=False):
        if self.scan() != expected or not self.node(expected).exists():
            raise HostError("相机 USB 地址或模式已改变，原连接已失效")
        owner = self.owner(expected)
        if claimed and owner != "usbfs":
            raise HostError(f"相机接口已不属于原会话，当前驱动为 {owner}")
        return owner

    def prepare(self, cam):
        driver = self.verify(cam)
        if driver == "free":
            return
        if driver != "usb-storage" or cam.pid not in TARGETS:
            raise HostError(f"目标接口被 {driver} 占用，未尝试强制接管")
        interface = self.interface(cam)
        if interface is None or read(interface/"bInterfaceClass").lower() != "08":
            raise HostError("无法确认目标存储接口类型")
        # Never detach any device that already exposes a disk, mounted or not.
        # Use a strict parent check rather than a substring of the port number.
        parent = interface.resolve(strict=True)
        for block in self.blocks.iterdir():
            try:
                if parent in block.resolve(strict=True).parents:
                    raise HostError("手机已将相机识别为磁盘，尚未开始检查或安装插件。"
                                    "请等待磁盘停止读写，在手机上安全移除后重试。"
                                    "看到“现在可以连接相机”再接入，请勿强制弹出或直接拔线。")
            except FileNotFoundError:
                continue
        storage = self.drivers/"usb-storage"
        if (storage/interface.name).resolve(strict=True) != parent or self.verify(cam) != "usb-storage":
            raise HostError("接口已变化，未执行解绑")
        write_sysfs(storage/"unbind", interface.name)
        if self.verify(cam) != "free":
            raise HostError("目标接口仍被驱动占用，未继续")
        self.emit("log", message=f"已仅释放相机接口 {interface.name}")
