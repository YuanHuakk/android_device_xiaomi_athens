#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Copy the pinned 406 earbud protocol inputs without running the OEM application."""

import argparse
import hashlib
import shutil
from pathlib import Path

INPUTS = {
    "system_ext/app/BluetoothExtension/BluetoothExtension.apk": (
        "BluetoothExtension.apk",
        "392ef7e2265f5df7739329e27b57f20a339533bea75a0752aa0e630256bac213",
    ),
    "system_ext/lib64/libxm_bluetooth.so": (
        "libxm_bluetooth.so",
        "b82f0c4c531e616566350741e3bd7e87ff39a319f58edd3823c22ab61c6b3c4e",
    ),
}


def prepare(stock: Path, output: Path) -> None:
    for relative, (_, expected) in INPUTS.items():
        source = stock / relative
        if hashlib.sha256(source.read_bytes()).hexdigest() != expected:
            raise ValueError(f"Not the reviewed Athens 406 input: {source}")
    output.mkdir(parents=True, exist_ok=True)
    for relative, (name, _) in INPUTS.items():
        shutil.copyfile(stock / relative, output / name)
        (output / name).chmod(0o644)
        print(output / name)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stock", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    prepare(args.stock.resolve(), args.output.resolve())


if __name__ == "__main__":
    main()
