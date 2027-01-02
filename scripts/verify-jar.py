#!/usr/bin/env python3
"""交叉校验最终 JAR 与外部材质包产物（CI 与本地可用）。

校验内容：
  - JAR 内清单与内置 Java ZIP 的 SHA-1 / 大小一致；
  - JAR 内 Java ZIP 与 dist 中 Java ZIP 逐字节一致；
  - JAR 内 Geyser mcpack / 映射与 Geyser ZIP、独立 mcpack 同源；
  - 开发清单不包含 tag / java.url，正式清单的标签与地址符合模板。
"""

import argparse
import hashlib
import re
import sys
import zipfile
from pathlib import Path
from urllib.parse import urlsplit

JAVA_ZIP_ENTRY = "resourcepacks/java/AeternumSeasons-Farming.zip"
MCPACK_ENTRY = "resourcepacks/geyser/AeternumSeasons-Farming.mcpack"
MAPPING_ENTRY = "resourcepacks/geyser/aeternumseasons-farming.json"
MANIFEST_ENTRY = "resourcepacks/manifest.properties"
SHA1_PATTERN = re.compile(r"^[0-9a-f]{40}$")


class VerifyError(RuntimeError):
    """校验失败。"""


def sha1_hex(data: bytes) -> str:
    return hashlib.sha1(data).hexdigest()


def zip_bytes(data: bytes, label: str) -> zipfile.ZipFile:
    import io

    try:
        return zipfile.ZipFile(io.BytesIO(data))
    except zipfile.BadZipFile as error:
        raise VerifyError(f"{label} 不是有效的 zip: {error}") from error


def check_zip(data: bytes, label: str, required: tuple[str, ...]) -> None:
    with zip_bytes(data, label) as zf:
        bad = zf.testzip()
        if bad is not None:
            raise VerifyError(f"{label} zip 校验失败: {bad}")
        names = set(zf.namelist())
        missing = [entry for entry in required if entry not in names]
        if missing:
            raise VerifyError(f"{label} 缺少必要条目: {', '.join(missing)}")


def read_entry(zf: zipfile.ZipFile, name: str, label: str) -> bytes:
    try:
        return zf.read(name)
    except KeyError as error:
        raise VerifyError(f"{label} 缺少条目 {name}") from error


def parse_manifest(data: bytes) -> dict[str, str]:
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError as error:
        raise VerifyError(f"manifest.properties 不是 UTF-8: {error}") from error
    values: dict[str, str] = {}
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in line:
            raise VerifyError(f"manifest.properties 行格式错误: {line!r}")
        key, value = line.split("=", 1)
        if key in values:
            raise VerifyError(f"manifest.properties 重复键: {key}")
        values[key] = value
    return values


def read_plugin_version(zf: zipfile.ZipFile) -> str:
    data = read_entry(zf, "plugin.yml", "JAR")
    text = data.decode("utf-8")
    match = re.search(
        r"^version:\s*[\"']?([^\"'\s#]+)", text, flags=re.MULTILINE
    )
    if match is None:
        raise VerifyError("JAR 内 plugin.yml 缺少 version")
    return match.group(1)


def verify(args: argparse.Namespace) -> str:
    jar_path = Path(args.jar)
    try:
        jar = zipfile.ZipFile(jar_path)
    except OSError as error:
        raise VerifyError(f"无法读取 JAR {jar_path}: {error}") from error
    except zipfile.BadZipFile as error:
        raise VerifyError(f"{jar_path} 不是有效的 JAR: {error}") from error
    with jar:
        bad = jar.testzip()
        if bad is not None:
            raise VerifyError(f"JAR 校验失败: {bad}")
        names = set(jar.namelist())
        for required in (
            "plugin.yml",
            "resourcepack.yml",
            MANIFEST_ENTRY,
            JAVA_ZIP_ENTRY,
            MCPACK_ENTRY,
            MAPPING_ENTRY,
        ):
            if required not in names:
                raise VerifyError(f"JAR 缺少必要资源: {required}")

        manifest = parse_manifest(read_entry(jar, MANIFEST_ENTRY, "JAR"))
        plugin_version = read_plugin_version(jar)
        version = args.version or plugin_version
        if plugin_version != version:
            raise VerifyError(
                f"plugin.yml 版本 {plugin_version!r} 与期望版本 {version!r} 不一致"
            )
        for key in ("schema", "channel", "version", "java.sha1", "java.size"):
            if key not in manifest:
                raise VerifyError(f"manifest.properties 缺少 {key}")
        if manifest["schema"] != "1":
            raise VerifyError(f"不支持的清单 schema: {manifest['schema']}")
        if manifest["version"] != version:
            raise VerifyError(
                f"清单版本 {manifest['version']!r} 与插件版本 {version!r} 不一致"
            )
        if args.channel not in ("development", "release"):
            raise VerifyError(f"未知的期望渠道: {args.channel}")
        if manifest["channel"] != args.channel:
            raise VerifyError(
                f"清单渠道 {manifest['channel']!r} 与期望渠道 {args.channel!r} 不一致"
            )
        sha1 = manifest["java.sha1"]
        if not SHA1_PATTERN.fullmatch(sha1):
            raise VerifyError(f"清单 java.sha1 格式错误: {sha1!r}")
        try:
            size = int(manifest["java.size"])
        except ValueError as error:
            raise VerifyError(
                f"清单 java.size 不是整数: {manifest['java.size']!r}"
            ) from error
        if size <= 0:
            raise VerifyError("清单 java.size 必须为正数")

        jar_java_zip = read_entry(jar, JAVA_ZIP_ENTRY, "JAR")
        if len(jar_java_zip) != size:
            raise VerifyError(
                f"JAR 内 Java ZIP 大小 {len(jar_java_zip)} 与清单 {size} 不一致"
            )
        if sha1_hex(jar_java_zip) != sha1:
            raise VerifyError("JAR 内 Java ZIP 的 SHA-1 与清单不一致")
        check_zip(jar_java_zip, "JAR 内 Java ZIP", ("pack.mcmeta",))

        try:
            dist_java_zip = Path(args.java_zip).read_bytes()
        except OSError as error:
            raise VerifyError(f"无法读取外部 Java ZIP: {error}") from error
        if dist_java_zip != jar_java_zip:
            raise VerifyError("外部 Java ZIP 与 JAR 内 Java ZIP 不一致")

        dist_geyser_zip = Path(args.geyser_zip).read_bytes()
        check_zip(
            dist_geyser_zip,
            "Geyser ZIP",
            (
                "custom_mappings/aeternumseasons-farming.json",
                "packs/AeternumSeasons-Farming.mcpack",
            ),
        )
        with zip_bytes(dist_geyser_zip, "Geyser ZIP") as geyser:
            geyser_mcpack = read_entry(
                geyser, "packs/AeternumSeasons-Farming.mcpack", "Geyser ZIP"
            )
            geyser_mapping = read_entry(
                geyser,
                "custom_mappings/aeternumseasons-farming.json",
                "Geyser ZIP",
            )
        try:
            dist_mcpack = Path(args.mcpack).read_bytes()
        except OSError as error:
            raise VerifyError(f"无法读取独立 mcpack: {error}") from error
        check_zip(dist_mcpack, "独立 mcpack", ("manifest.json",))
        if dist_mcpack != geyser_mcpack:
            raise VerifyError("独立 mcpack 与 Geyser ZIP 内的 mcpack 不一致")
        jar_mcpack = read_entry(jar, MCPACK_ENTRY, "JAR")
        jar_mapping = read_entry(jar, MAPPING_ENTRY, "JAR")
        if jar_mcpack != dist_mcpack:
            raise VerifyError("JAR 内 Geyser mcpack 与 dist 产物不一致")
        if jar_mapping != geyser_mapping:
            raise VerifyError("JAR 内 Geyser 映射与 Geyser ZIP 内映射不一致")
        check_zip(jar_mcpack, "JAR 内 mcpack", ("manifest.json",))

        if args.channel == "development":
            if "tag" in manifest or "java.url" in manifest:
                raise VerifyError("开发版清单不得包含 tag 或 java.url")
        else:
            if args.tag != f"v{version}-release":
                raise VerifyError(
                    f"正式标签不匹配: 期望 v{version}-release，实际 {args.tag!r}"
                )
            if manifest.get("tag") != args.tag:
                raise VerifyError(
                    f"清单 tag {manifest.get('tag')!r} 与标签 {args.tag!r} 不一致"
                )
            if args.server_url.strip().rstrip("/") == "":
                raise VerifyError("正式校验需要 --server-url")
            if not args.repository.strip():
                raise VerifyError("正式校验需要 --repository")
            expected_url = (
                f"{args.server_url.strip().rstrip('/')}/{args.repository.strip()}"
                f"/releases/download/{args.tag}/AeternumSeasons-Farming.zip"
            )
            if manifest.get("java.url") != expected_url:
                raise VerifyError(
                    f"清单 java.url 与模板不一致: {manifest.get('java.url')!r} "
                    f"!= {expected_url!r}"
                )
            parts = urlsplit(expected_url)
            if parts.scheme not in ("http", "https") or not parts.hostname:
                raise VerifyError(f"清单 java.url 无效: {expected_url}")

    return (
        f"校验通过: {jar_path.name} [{args.channel}, version={version}, "
        f"java.sha1={sha1}, java.size={size}]"
    )


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--java-zip", required=True)
    parser.add_argument("--geyser-zip", required=True)
    parser.add_argument("--mcpack", required=True)
    parser.add_argument("--channel", default="development")
    parser.add_argument("--version", default="")
    parser.add_argument("--tag", default="")
    parser.add_argument("--repository", default="")
    parser.add_argument("--server-url", default="")
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    try:
        print(verify(parse_args(argv)))
        return 0
    except VerifyError as error:
        print(f"校验失败: {error}", file=sys.stderr)
        return 1
    except OSError as error:
        print(f"校验失败: 文件操作错误: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
