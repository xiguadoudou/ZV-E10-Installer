import ctypes.util
import os


def find_library(*a, **k):
    candidates = []
    custom = os.environ.get("ZVP_LIBUSB_SO", "")
    if custom:
        candidates.append(custom)
    prefix = os.environ.get("PREFIX", "")
    if prefix:
        candidates.extend([
            os.path.join(prefix, "lib", "libusb-1.0.so"),
            os.path.join(prefix, "lib", "libusb-1.0.so.0"),
        ])
    for path in candidates:
        if path and os.path.exists(path):
            return path
    return ctypes.util.find_library("usb-1.0")
