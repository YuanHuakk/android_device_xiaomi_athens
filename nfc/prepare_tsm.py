#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Prepare the stock Athens TSM APK for the ROM's NFC signing identity."""

import argparse
import copy
import os
import re
import struct
import subprocess
import tempfile
from collections.abc import Iterator
from pathlib import Path
from zipfile import ZipFile


PERMISSIONS = {
    "com.miui.tsmclient.permission.CALL_PUBLIC_TSM_FEATURE_SERVICE",
    "com.miui.tsmclient.permission.CTA_CONFIRM",
    "com.miui.tsmclient.permission.TSM_GROUP",
}
# SHA-256 of the original Xiaomi signer used by both TSM and Mi Pay in stock 406.
XIAOMI_SIGNER = "C9009D01EBF9F5D0302BC71B2FE9AA9A47A432BBA17308A3111B75D7B2149025"
ANDROID_NS = "http://schemas.android.com/apk/res/android"
MANIFEST = "AndroidManifest.xml"
KNOWN_CERTS = 0x0101062A
PROTECTION_LEVEL = 0x01010009
NAME = 0x01010003
SHARED_UID = 0x0101000B
SIGNATURE_OR_SYSTEM = 3
# PermissionInfo normalizes the original value to signature|privileged.
SIGNATURE_PRIVILEGED_KNOWN_SIGNER = 0x08000012
STRING = 3
NO_STRING = 0xFFFFFFFF
CHUNK = struct.Struct("<HHI")
POOL = struct.Struct("<5I")
ELEMENT = struct.Struct("<II6H")
ATTRIBUTE = struct.Struct("<IIIHBBI")
JAR_SIGNATURE = re.compile(
    r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", re.I
)
TREE = Path(__file__).resolve().parents[4]
JAVA = TREE / "prebuilts/jdk/jdk25/linux-x86/bin/java"
SMALI_TOOLS = TREE / "prebuilts/extract-tools/common/smali"
FEATURE_PROVIDER = "com/miui/tsmclient/database/TSMFeatureProvider"


def patch_feature_provider(text: str) -> str:
    helper = "athensIsWalletFeatureCaller(Ljava/lang/String;)Z"
    if text.count(helper) == 2:
        return text
    method = re.compile(
        r"(?ms)^\.method public call\(Ljava/lang/String;Ljava/lang/String;"
        r"Landroid/os/Bundle;\)Landroid/os/Bundle;\n.*?^\.end method$"
    )
    match = method.search(text)
    if not match:
        raise ValueError("TSM feature provider call method is absent")
    guard = re.compile(
        rf"(?m)^    invoke-direct \{{p0\}}, L{FEATURE_PROVIDER};->a\(\)Z\n"
        r"(?:\s*\.line \d+\n)*\s*move-result p3\n"
        r"(?:\s*\.line \d+\n)*\s*if-nez p3, (?P<authorized>:cond_[0-9a-f]+)$"
    )

    def insert_wallet_check(found: re.Match[str]) -> str:
        return (
            found[0]
            + f"\n\n    invoke-direct {{p0, p1}}, L{FEATURE_PROVIDER};->{helper}\n"
            + "    move-result p3\n"
            + f"    if-nez p3, {found['authorized']}"
        )

    patched, count = guard.subn(insert_wallet_check, match[0])
    if count != 1:
        raise ValueError("Unexpected signature guard in the TSM feature provider")

    digest = "\n".join(
        f"        {int.from_bytes(bytes([byte]), signed=True):#x}t"
        for byte in bytes.fromhex(XIAOMI_SIGNER)
    )
    return text[: match.start()] + patched + text[match.end() :] + f"""

.method private {helper}
    .locals 5

    const/4 v0, 0x0
    const-string v1, "feature"
    invoke-virtual {{v1, p1}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v1
    if-eqz v1, :denied

    :try_start
    invoke-virtual {{p0}}, Landroid/content/ContentProvider;->getCallingPackage()Ljava/lang/String;
    move-result-object v2
    const-string v1, "com.mipay.wallet"
    invoke-virtual {{v1, v2}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v1
    if-eqz v1, :denied

    invoke-virtual {{p0}}, Landroid/content/ContentProvider;->getContext()Landroid/content/Context;
    move-result-object v1
    invoke-virtual {{v1}}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
    move-result-object v1
    const/16 v3, 0x20
    new-array v3, v3, [B
    fill-array-data v3, :wallet_signer
    const/4 v4, 0x1
    invoke-virtual {{v1, v2, v3, v4}}, Landroid/content/pm/PackageManager;->hasSigningCertificate(Ljava/lang/String;[BI)Z
    move-result v0
    :try_end
    .catch Ljava/lang/RuntimeException; {{:try_start .. :try_end}} :denied

    :denied
    return v0

    :wallet_signer
    .array-data 1
{digest}
    .end array-data
.end method
"""


def patch_consent_dialog(text: str) -> str:
    method = re.compile(r"(?ms)^\.method private W3\(\)V\n.*?^\.end method$")
    match = method.search(text)
    if not match:
        raise ValueError("TSM consent declaration method is absent")
    if 'const-string v0, "TSM consent dialog unavailable"' in match[0]:
        return text
    catch = re.compile(
        r"\.catch Landroid/content/ActivityNotFoundException;"
        r" \{[^\n]+\} (?P<label>:catch_[0-9a-f]+)\n.*?"
        r"^    (?P=label)\n(?P<accept>    invoke-direct \{p0\}, Lg8/g;->O3\(\)V)",
        re.M | re.S,
    )
    handler = catch.search(match[0])
    if not handler:
        raise ValueError("Unexpected missing consent declaration handler")
    start, end = handler.span("accept")
    replacement = (
        '    const-string v0, "TSM consent dialog unavailable"\n'
        "    invoke-static {v0}, Lcom/miui/tsmclient/util/w1;->c(Ljava/lang/String;)V\n"
        "    invoke-direct {p0}, Lg8/g;->P3()V"
    )
    body = match[0][:start] + replacement + match[0][end:]
    return text[: match.start()] + body + text[match.end() :]


def patch_apk_code(apk: ZipFile, work: Path, java: Path, tools: Path) -> dict[str, bytes]:
    replacements = {}
    for dex, class_file, patch in (
        ("classes.dex", f"{FEATURE_PROVIDER}.smali", patch_feature_provider),
        ("classes2.dex", "g8/g.smali", patch_consent_dialog),
    ):
        source = work / dex
        source.write_bytes(apk.read(dex))
        classes = work / f"{dex}-smali"
        subprocess.run(
            [
                java, "-jar", tools / "baksmali.jar", "disassemble",
                "--jobs", "1", "-o", classes, source,
            ],
            check=True,
        )
        target = classes / class_file
        before = target.read_text()
        after = patch(before)
        if after == before:
            continue
        target.write_text(after)
        assembled = work / f"patched-{dex}"
        # Stable relative input paths and single-threaded assembly keep dex layout reproducible.
        subprocess.run(
            [
                java.resolve(), "-jar", (tools / "smali.jar").resolve(), "assemble",
                "--api", "29", "--jobs", "1", "-o", assembled, classes.name,
            ],
            cwd=work,
            check=True,
        )
        replacements[dex] = assembled.read_bytes()
    return replacements


def chunks(xml: bytes) -> Iterator[tuple[int, int, bytes]]:
    offset = CHUNK.size
    while offset < len(xml):
        kind, header_size, size = CHUNK.unpack_from(xml, offset)
        if not CHUNK.size <= header_size <= size <= len(xml) - offset:
            raise ValueError("Invalid binary manifest chunk")
        yield kind, header_size, xml[offset : offset + size]
        offset += size


def read_string_pool(chunk: bytes) -> tuple[list[str], int]:
    count, styles, flags, start, style_start = POOL.unpack_from(chunk, CHUNK.size)
    if styles or flags or style_start or start != CHUNK.size + POOL.size + 4 * count:
        raise ValueError("Expected the stock TSM UTF-16 manifest string pool")
    strings = []
    for index in range(count):
        offset_entry = CHUNK.size + POOL.size + 4 * index
        offset = start + struct.unpack_from("<I", chunk, offset_entry)[0]
        length = struct.unpack_from("<H", chunk, offset)[0]
        if length >= 0x8000:
            raise ValueError("Unexpected long TSM manifest string")
        end = offset + 2 + 2 * length
        if chunk[end : end + 2] != b"\0\0":
            raise ValueError("Invalid TSM manifest string")
        strings.append(chunk[offset + 2 : end].decode("utf-16le"))
    return strings, start


def append_strings(chunk: bytes, count: int, start: int, *strings: str) -> bytes:
    offsets = bytearray(chunk[CHUNK.size + POOL.size : start])
    encoded = bytearray(chunk[start:])
    for value in strings:
        utf16 = value.encode("utf-16le")
        offsets += struct.pack("<I", len(encoded))
        encoded += struct.pack("<H", len(utf16) // 2) + utf16 + b"\0\0"
    encoded += b"\0" * (-len(encoded) % 4)
    header_size = CHUNK.size + POOL.size
    start = header_size + len(offsets)
    return (
        CHUNK.pack(1, header_size, start + len(encoded))
        + POOL.pack(count + len(strings), 0, 0, start, 0)
        + offsets
        + encoded
    )


def patch_manifest(xml: bytes) -> bytes:
    if CHUNK.unpack_from(xml) != (3, CHUNK.size, len(xml)):
        raise ValueError("Not an Android binary XML manifest")
    nodes = list(chunks(xml))
    if (
        len(nodes) < 3
        or nodes[0][:2] != (1, CHUNK.size + POOL.size)
        or nodes[1][:2] != (0x180, CHUNK.size)
    ):
        raise ValueError("Unexpected TSM manifest layout")
    pool = nodes[0][2]
    strings, start = read_string_pool(pool)
    resource_ids = [
        resource_id
        for (resource_id,) in struct.iter_unpack("<I", nodes[1][2][CHUNK.size :])
    ]
    if len(resource_ids) > len(strings):
        raise ValueError("Invalid TSM manifest resource map")

    def resource_id(index: int) -> int:
        return resource_ids[index] if index < len(resource_ids) else 0

    package_checked = False
    seen = set()
    changes = {}
    for index, (kind, header, node) in enumerate(nodes[2:], start=2):
        if kind != 0x102:
            continue
        element = ELEMENT.unpack_from(node, header)
        _, name, attr_start, attr_size, count, _, _, _ = element
        tag = strings[name]
        if tag not in {"manifest", "permission"}:
            continue
        attr_start += header
        if attr_size != ATTRIBUTE.size or attr_start + count * attr_size != len(node):
            raise ValueError(f"Unexpected attributes in the TSM {tag} element")
        attrs = [
            ATTRIBUTE.unpack_from(node, attr_start + i * attr_size) for i in range(count)
        ]
        by_id = {resource_id(attr[1]): i for i, attr in enumerate(attrs)}
        if tag == "manifest":
            package = next(
                (attr for attr in attrs if strings[attr[1]] == "package"), None
            )
            if (
                package is None
                or package[-2] != STRING
                or strings[package[-1]] != "com.miui.tsmclient"
            ):
                raise ValueError("Expected com.miui.tsmclient")
            shared_uid = attrs[by_id[SHARED_UID]]
            if shared_uid[-2] != STRING or strings[shared_uid[-1]] != "android.uid.nfc":
                raise ValueError("The TSM shared NFC UID is absent")
            package_checked = True
            continue

        permission = attrs[by_id[NAME]]
        if permission[-2] != STRING or strings[permission[-1]] not in PERMISSIONS:
            continue
        name = strings[permission[-1]]
        if name in seen:
            raise ValueError(f"Duplicate permission: {name}")
        seen.add(name)
        protection_offset = attr_start + by_id[PROTECTION_LEVEL] * attr_size
        protection = attrs[by_id[PROTECTION_LEVEL]]
        if protection[-2] != 0x11 or protection[2] != NO_STRING:
            raise ValueError(f"Unexpected protection level encoding for {name}")
        known_cert_index = by_id.get(KNOWN_CERTS)
        if known_cert_index is not None:
            cert = attrs[known_cert_index]
            if (
                protection[-1] != SIGNATURE_PRIVILEGED_KNOWN_SIGNER
                or cert[-2] != STRING
                or strings[cert[-1]] != XIAOMI_SIGNER
            ):
                raise ValueError(f"Unexpected known signer already set for {name}")
            continue
        if protection[-1] != SIGNATURE_OR_SYSTEM:
            raise ValueError(f"Unexpected protection level for {name}")
        changes[index] = (header, count, protection_offset)

    if (
        not package_checked
        or seen != PERMISSIONS
        or len(changes) not in {0, len(PERMISSIONS)}
    ):
        raise ValueError("TSM manifest did not match the expected permission set")
    if not changes:
        return xml
    if KNOWN_CERTS in resource_ids:
        raise ValueError("TSM manifest already includes the knownCerts resource ID")

    attr_index = len(strings)
    signer_index = attr_index + 1
    # Extend the map to the new attribute's string index without renumbering old strings.
    resource_ids.extend([0] * (attr_index - len(resource_ids)))
    resource_ids.append(KNOWN_CERTS)
    mapped = struct.pack(f"<{len(resource_ids)}I", *resource_ids)
    result = bytearray(xml[:CHUNK.size])
    result += append_strings(pool, len(strings), start, "knownCerts", XIAOMI_SIGNER)
    result += CHUNK.pack(0x180, CHUNK.size, CHUNK.size + len(mapped)) + mapped
    known_cert = ATTRIBUTE.pack(
        strings.index(ANDROID_NS), attr_index, signer_index, 8, 0, STRING, signer_index
    )
    for index, (_, _, node) in enumerate(nodes[2:], start=2):
        if index not in changes:
            result += node
            continue
        header, count, protection_offset = changes[index]
        patched = bytearray(node) + known_cert
        struct.pack_into("<I", patched, 4, len(patched))
        struct.pack_into("<H", patched, header + 12, count + 1)
        struct.pack_into(
            "<I", patched, protection_offset + 16, SIGNATURE_PRIVILEGED_KNOWN_SIGNER
        )
        result += patched
    struct.pack_into("<I", result, 4, len(result))
    return bytes(result)


def rewrite_apk(
    source: Path, output: Path, *, java: Path = JAVA, smali_tools: Path = SMALI_TOOLS
) -> None:
    """Write an unsigned APK for Soong, preserving other APK entries' contents."""
    if source.resolve() == output.resolve():
        raise ValueError("The output of rewrite_apk must differ from the input")
    with ZipFile(source) as original, tempfile.TemporaryDirectory(prefix="tsm-dex-") as temp:
        replacements = patch_apk_code(original, Path(temp), java, smali_tools)
        replacements[MANIFEST] = patch_manifest(original.read(MANIFEST))
        with ZipFile(output, "w") as rewritten:
            rewritten.comment = original.comment
            for entry in original.infolist():
                if JAR_SIGNATURE.fullmatch(entry.filename):
                    continue
                data = replacements.get(entry.filename)
                if data is None:
                    data = original.read(entry)
                rewritten.writestr(copy.copy(entry), data)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sdk = TREE / "prebuilts/sdk/tools/linux"
    parser.add_argument("--stock-apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument(
        "--unsigned", action="store_true", help="Leave signing to Soong"
    )
    parser.add_argument("--key", type=Path, help="NFC signing key (.pk8)")
    parser.add_argument("--cert", type=Path, help="NFC signing certificate (.x509.pem)")
    parser.add_argument("--java", type=Path, default=JAVA)
    parser.add_argument("--smali-tools", type=Path, default=SMALI_TOOLS)
    parser.add_argument("--apksigner-jar", type=Path, default=sdk / "lib/apksigner.jar")
    parser.add_argument("--zipalign", type=Path, default=sdk / "bin/zipalign")
    args = parser.parse_args()
    if args.unsigned and (args.key or args.cert):
        parser.error("--unsigned does not accept signing credentials")
    if not args.unsigned and not (args.key and args.cert):
        parser.error("Specify --key and --cert or choose --unsigned")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(
        prefix="athens-tsm-", dir=args.output.parent
    ) as temp:
        work = Path(temp)
        rewritten = work / "rewritten.apk"
        rewrite_apk(args.stock_apk, rewritten, java=args.java, smali_tools=args.smali_tools)
        result = rewritten
        if not args.unsigned:
            aligned = work / "aligned.apk"
            result = work / "signed.apk"
            subprocess.run(
                [args.zipalign, "-f", "-P", "16", "4", rewritten, aligned], check=True
            )
            signer = [
                args.java, "--enable-native-access=ALL-UNNAMED", "-jar", args.apksigner_jar
            ]
            subprocess.run(
                signer
                + [
                    "sign", "--v4-signing-enabled", "false", "--key", args.key,
                    "--cert", args.cert, "--out", result, aligned,
                ],
                check=True,
            )
            subprocess.run(signer + ["verify", result], check=True)
            subprocess.run([args.zipalign, "-c", "-P", "16", "4", result], check=True)
        os.replace(result, args.output)


if __name__ == "__main__":
    main()
