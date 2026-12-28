# Post-build: make a merged flash image (bootloader + partitions + app) for the
# watch at address 0x0, so one esptool write_flash brings a bare board up.
Import("env")

import glob
import os
import re
import shutil
import subprocess
import sys


def _merged_bin(source, target, env):
    build = env.subst("$BUILD_DIR")
    proj = env.subst("$PROJECT_DIR")
    packages = env.subst("$PROJECT_PACKAGES_DIR")

    version = "1.0.0"
    try:
        text = open(os.path.join(proj, "src", "board.h"), "r", encoding="utf-8").read()
        m = re.search(r'FW_VERSION\s*=\s*"([^"]+)"', text)
        if m:
            version = m.group(1)
    except OSError:
        pass

    esptool = None
    # Linux and macOS packages ship an extensionless esptool beside the Windows .exe.
    for folder in ("tool-esptool", "tool-esptoolpy"):
        for name in ("esptool.exe", "esptool", "esptool.py"):
            cand = os.path.join(packages, folder, name)
            if os.path.isfile(cand):
                esptool = cand
                break
        if esptool is not None:
            break
    if esptool is None:
        for folder in glob.glob(os.path.join(packages, "*esptool*")):
            for name in ("esptool.exe", "esptool", "esptool.py"):
                cand = os.path.join(folder, name)
                if os.path.isfile(cand):
                    esptool = cand
                    break
            if esptool is not None:
                break
    if esptool is None:
        esptool = shutil.which("esptool") or shutil.which("esptool.py")
    if esptool is None:
        print("[merge] esptool not found, skipped")
        return
    boot_app0 = os.path.join(packages, "framework-arduinoespressif32", "tools",
                             "partitions", "boot_app0.bin")
    out = os.path.join(build, "SignalIntelGo-Watch-%s-merged.bin" % version)
    files = [
        ("0x0", os.path.join(build, "bootloader.bin")),
        ("0x8000", os.path.join(build, "partitions.bin")),
        ("0xe000", boot_app0),
        ("0x10000", os.path.join(build, "firmware.bin")),
    ]
    if not all(os.path.exists(path) for _, path in files):
        print("[merge] missing bootloader/partition files, skipped")
        return
    cmd = ([sys.executable, esptool] if esptool.endswith(".py") else [esptool])
    cmd += ["--chip", "esp32s3", "merge-bin", "-o", out,
           "--flash-mode", "keep", "--flash-freq", "keep", "--flash-size", "16MB"]
    for addr, path in files:
        cmd += [addr, path]
    subprocess.check_call(cmd)
    print("[merge] wrote %s (%d bytes)" % (out, os.path.getsize(out)))


env.AddPostAction("$BUILD_DIR/${PROGNAME}.bin", _merged_bin)
