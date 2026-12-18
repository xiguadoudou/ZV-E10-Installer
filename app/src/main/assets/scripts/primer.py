"""Short-lived over the mode transition only. Never used after ready."""
import os
import sys
from usb_host import Camera, UsbHost, MSC

repo_dir = os.environ["ZVP_REPO_DIR"]
os.environ["PMCA_ROOT"] = os.path.join(repo_dir, "third_party", "pmca")
sys.path.insert(0, os.path.join(repo_dir, "third_party", "camtool"))

import jiritsu_lib as J
from pmca.usb.driver.generic import GenericUsbDriver
from pmca.usb.driver.generic.libusb import UsbBackend
from pmca.usb.sony import SonySenserAuthDevice
import usb.util


def main():
    expected = Camera(sys.argv[1], MSC, int(sys.argv[2]), int(sys.argv[3]))
    host = UsbHost(lambda _event, message: print(message, flush=True))
    host.verify(expected)
    d = J.find(J.MSC_PID)
    if d is None:
        raise RuntimeError("初始 USB 设备在准备期间离线")
    expected.validate(d)
    try:
        host.prepare(expected)
        usb.util.claim_interface(d, 0)
        host.verify(expected, claimed=True)
        backend = UsbBackend(d)
        d.default_timeout = int(os.environ["CAM_USB_TIMEOUT"])
        a = SonySenserAuthDevice(GenericUsbDriver(backend))
        a.start()
        a.authenticate()
    finally:
        usb.util.dispose_resources(d)
    print("PRIMER_AUTH_DONE", flush=True)


if __name__ == "__main__":
    main()
