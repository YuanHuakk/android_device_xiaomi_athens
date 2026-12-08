#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Stage the original NFC apps and shared libraries from Athens HyperOS 406."""

import argparse
import hashlib
import shutil
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile


# Verify the complete file so the OEM APK signing blocks are preserved.
STOCK_FILES = {
    "product/pangu/system/app/XMNfcNci/XMNfcNci.apk":
        "d91b553aec59c9a5047d61fbce7934cdf4644c4c6e7c67eb705100bae258c883",
    "product/app/MITSMClient/MITSMClient.apk":
        "b54d9c4594a9b586fccbda23d88084f59e5f06e61d44946b604087991c8bb7f2",
    "system/app/SecureElement/SecureElement.apk":
        "36ffa0680e49f6b10d18b7a5ff88456ff87b6a3403a104fa0d5023c472acaa00",
    "system_ext/framework/com.nxp.nfc.jar":
        "e7635c771ae7b7551c47a4de442c19c31d64a56500d7c136535e4e5ed4faeee4",
    "system_ext/framework/com.nxp.nfc.nq.jar":
        "6d1dbf0a7bb574bdcabe0387950dd5b7aa86f52b465bf41d918b93eedfc9dda9",
    "system_ext/etc/permissions/com.nxp.nfc.xml":
        "da9e1f005665753ab58ac4965ca1d0b8c8673f1ce4e6f0effebd3ad37beeb7a4",
    "system_ext/framework/miui-framework.jar":
        "1d9a5ba9d8fd9ddbbc60ef3d042bfd8475665b9d0cc3ca262c425ab30e5a24c5",
}

TREE = Path(__file__).resolve().parents[4]
JAVA = TREE / "prebuilts/jdk/jdk21/linux-x86/bin/java"
SMALI = TREE / "prebuilts/extract-tools/common/smali"
XIAOMI_NFC = Path("system_ext/framework/com.xiaomi.nfc.jar")
XIAOMI_NFC_SHA256 = "411b6621d104315e59f3513cb7d92b0b2d4c3147d0db163018617c12601855b9"
ADAPTER = "Lcom/xiaomi/nfc/"


def verify(path: Path, expected: str) -> None:
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != expected:
        raise ValueError(f"{path} does not match Athens HyperOS 406")


def replace_once(source: str, original: str, replacement: str) -> str:
    if source.count(original) != 1:
        raise ValueError(f"Unexpected 406 Xiaomi NFC bytecode: {original}")
    return source.replace(original, replacement)


def patch_xiaomi_library(source: Path, output: Path) -> None:
    verify(source, XIAOMI_NFC_SHA256)
    with TemporaryDirectory(dir=output.parent, prefix=".xiaomi-nfc-") as temporary:
        work = Path(temporary)
        dex = work / "classes.dex"
        classes = work / "smali"
        with ZipFile(source) as archive:
            dex.write_bytes(archive.read("classes.dex"))
        subprocess.run([JAVA, "-jar", SMALI / "baksmali.jar", "disassemble",
                        "--api", "36", "-o", classes, dex], check=True)
        directory = classes / "com/xiaomi/nfc"
        stub = directory / "IMiNfcAdapter$Stub.smali"
        code = stub.read_text()
        code = replace_once(
            code, "    .line 163\n    const/4 v0, 0x1",
            f"    invoke-static {{p0, p1, p2, p3}}, {ADAPTER}AthensTsmRecovery;"
            "->dispatchOwnerStop(Ljava/lang/Object;ILandroid/os/Parcel;Landroid/os/Parcel;)Z\n"
            "    move-result v0\n"
            "    if-eqz v0, :athens_stock_dispatch\n"
            "    return v0\n\n"
            "    :athens_stock_dispatch\n"
            "    .line 163\n    const/4 v0, 0x1",
        )
        for method, regs, args, result in (
            ("startPoll", "{p0}", "", "V"),
            ("stopPoll", "{p0, v1}", "I", "V"),
            ("deactivateSeInterface", "{p0}", "", "I"),
            ("activateSeInterface", "{p0}", "", "I"),
        ):
            code = replace_once(
                code,
                f"invoke-virtual {regs}, {ADAPTER}IMiNfcAdapter$Stub;->{method}({args}){result}",
                f"invoke-static {regs}, {ADAPTER}AthensRawSeSession;"
                f"->{method}(Ljava/lang/Object;{args}){result}",
            )
        stub.write_text(code)

        client = directory / "MiNfcAdapter.smali"
        code = client.read_text()
        code = replace_once(code, ".method public stopPoll(I)V\n    .registers 3",
                            ".method public stopPoll(I)V\n    .registers 4")
        code = replace_once(
            code, f"invoke-interface {{v0, p1}}, {ADAPTER}IMiNfcAdapter;->stopPoll(I)V",
            f"iget-object v1, p0, {ADAPTER}MiNfcAdapter;->mContext:Landroid/content/Context;\n"
            f"    invoke-static {{v1, v0, p1}}, {ADAPTER}AthensTsmRecovery;"
            "->stopPollWithOwner(Landroid/content/Context;Ljava/lang/Object;I)Z\n"
            "    move-result v1\n"
            "    if-nez v1, :try_end_5\n\n"
            f"    invoke-interface {{v0, p1}}, {ADAPTER}IMiNfcAdapter;->stopPoll(I)V",
        )
        code = replace_once(
            code, f"invoke-interface {{v0}}, {ADAPTER}IMiNfcAdapter;->startPoll()V",
            f"invoke-interface {{v0}}, {ADAPTER}IMiNfcAdapter;->startPoll()V\n\n"
            f"    iget-object v0, p0, {ADAPTER}MiNfcAdapter;->mContext:Landroid/content/Context;\n"
            f"    invoke-static {{v0}}, {ADAPTER}AthensTsmRawMode;"
            "->afterStartPoll(Landroid/content/Context;)V",
        )
        client.write_text(code)
        subprocess.run([JAVA, "-jar", SMALI / "smali.jar", "assemble",
                        "--api", "36", "-o", dex, classes], check=True)
        derived = work / output.name
        with ZipFile(source) as original, ZipFile(derived, "w") as result:
            for entry in original.infolist():
                result.writestr(entry, dex.read_bytes() if entry.filename == "classes.dex"
                                else original.read(entry))
        if not output.exists() or derived.read_bytes() != output.read_bytes():
            derived.replace(output)


def prepare(stock: Path, output: Path) -> None:
    if output.exists():
        for relative, expected in STOCK_FILES.items():
            verify(output / Path(relative).name, expected)
        patch_xiaomi_library(stock / XIAOMI_NFC, output / "athens-stock-xiaomi-nfc.jar")
        return

    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=output.parent, prefix=".stock-nfc-") as temporary:
        staging = Path(temporary) / "inputs"
        staging.mkdir()
        for relative, expected in STOCK_FILES.items():
            destination = staging / Path(relative).name
            shutil.copyfile(stock / relative, destination)
            verify(destination, expected)
        patch_xiaomi_library(stock / XIAOMI_NFC, staging / "athens-stock-xiaomi-nfc.jar")
        staging.rename(output)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stock", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        prepare(args.stock, args.output)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")
    print(args.output.resolve())


if __name__ == "__main__":
    main()
