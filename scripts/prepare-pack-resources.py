#!/usr/bin/env python3
"""为 Maven 打包准备 JAR 内置材质包资源与只读清单。

流程：
  1. 校验 pom.xml 与 plugin.yml 的插件版本一致；
  2. 调用 scripts/build-packs.py 生成 dist/ 下三个材质包产物；
  3. 校验归档完整性与必要条目；
  4. 把 Java ZIP 与 Geyser 同批次的 mcpack / 映射写入临时目录，生成清单，
     逐字节复核后整体替换 target/classes/resourcepacks/。

只使用 Python 标准库。失败时以非零状态退出，不沿用旧 ZIP 或旧清单。
"""

import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from urllib.parse import urlsplit

REPO_ROOT = Path(__file__).resolve().parent.parent
JAVA_ZIP_NAME = "AeternumSeasons-Farming.zip"
GEYSER_ZIP_NAME = "Geyser-Farming-2.0.zip"
MCPACK_NAME = "AeternumSeasons-Farming.mcpack"
MAPPING_NAME = "aeternumseasons-farming.json"
JAVA_ZIP_REL = f"java/{JAVA_ZIP_NAME}"
GEYSER_MCPACK_REL = f"geyser/{MCPACK_NAME}"
GEYSER_MAPPING_REL = f"geyser/{MAPPING_NAME}"
SHA1_PATTERN = re.compile(r"^[0-9a-f]{40}$")
REPOSITORY_PATTERN = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
TAG_PATTERN = re.compile(r"^[A-Za-z0-9._+-]+$")


class BuildError(RuntimeError):
    """打包准备阶段的可读错误。"""


def sha1_hex(data: bytes) -> str:
    return hashlib.sha1(data).hexdigest()


def read_pom_version(pom_path: Path) -> str:
    try:
        root = ET.parse(pom_path).getroot()
    except (OSError, ET.ParseError) as error:
        raise BuildError(f"无法读取 {pom_path}: {error}") from error
    for child in root:
        if child.tag.rsplit("}", 1)[-1] == "version" and child.text:
            return child.text.strip()
    raise BuildError(f"{pom_path} 缺少项目版本")


def read_plugin_yml_version(plugin_yml: Path) -> str:
    try:
        text = plugin_yml.read_text(encoding="utf-8")
    except OSError as error:
        raise BuildError(f"无法读取 {plugin_yml}: {error}") from error
    match = re.search(
        r"^version:\s*[\"']?([^\"'\s#]+)", text, flags=re.MULTILINE
    )
    if match is None:
        raise BuildError(f"{plugin_yml} 缺少 version")
    return match.group(1)


def check_versions(repo_root: Path) -> str:
    pom_version = read_pom_version(repo_root / "pom.xml")
    plugin_version = read_plugin_yml_version(
        repo_root / "src" / "main" / "resources" / "plugin.yml"
    )
    if pom_version != plugin_version:
        raise BuildError(
            "版本不一致: pom.xml 为 "
            f"'{pom_version}'，plugin.yml 为 '{plugin_version}'"
        )
    return pom_version


def validate_server_url(server_url: str) -> str:
    value = server_url.strip()
    if not value:
        raise BuildError("正式发布必须提供 -Dpack.serverUrl")
    try:
        parts = urlsplit(value)
        port = parts.port
    except ValueError as error:
        raise BuildError(f"无效的 serverUrl: {value}") from error
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise BuildError(f"无效的 serverUrl: {value}")
    if parts.username is not None or parts.password is not None:
        raise BuildError("serverUrl 不能包含用户凭据")
    if parts.query or parts.fragment or parts.path not in ("", "/"):
        raise BuildError("serverUrl 只能是协议、主机和可选端口")
    if port == 0:
        raise BuildError("serverUrl 端口不能为 0")
    return value.rstrip("/")


def resolve_release_url(channel: str, version: str, server_url: str,
                        repository: str, tag: str) -> str | None:
    if channel not in ("development", "release"):
        raise BuildError(f"未知的打包渠道: {channel!r}（只支持 development / release）")
    if channel == "development":
        return None

    expected_tag = f"v{version}-release"
    if tag != expected_tag:
        raise BuildError(
            f"正式标签与版本不匹配: 期望 {expected_tag}，实际 {tag!r}"
        )
    if not TAG_PATTERN.fullmatch(tag):
        raise BuildError(f"正式标签含非法字符: {tag!r}")
    base = validate_server_url(server_url)
    if not REPOSITORY_PATTERN.fullmatch(repository):
        raise BuildError(
            f"无效的 repository: {repository!r}（期望 owner/repo 形式）"
        )
    java_url = (
        f"{base}/{repository}/releases/download/{tag}/{JAVA_ZIP_NAME}"
    )
    url_parts = urlsplit(java_url)
    if url_parts.scheme not in ("http", "https") or not url_parts.hostname:
        raise BuildError(f"生成的发布下载地址无效: {java_url}")
    return java_url


def manifest_lines(channel: str, version: str, sha1: str, size: int,
                   release_url: str | None) -> list[str]:
    if channel == "development":
        if release_url is not None:
            raise BuildError("开发版清单不得包含发布下载地址")
        return [
            "schema=1",
            "channel=development",
            f"version={version}",
            f"java.sha1={sha1}",
            f"java.size={size}",
        ]
    if channel != "release" or not release_url:
        raise BuildError("正式版清单需要发布下载地址")
    return [
        "schema=1",
        "channel=release",
        f"version={version}",
        f"tag=v{version}-release",
        f"java.url={release_url}",
        f"java.sha1={sha1}",
        f"java.size={size}",
    ]


def read_zip_entry(zip_path: Path, entry: str) -> bytes:
    try:
        with zipfile.ZipFile(zip_path) as zf:
            return zf.read(entry)
    except KeyError as error:
        raise BuildError(f"{zip_path} 缺少条目 {entry}") from error
    except (OSError, zipfile.BadZipFile) as error:
        raise BuildError(f"无法读取 {zip_path}: {error}") from error


def validate_zip(path: Path, required_entries: tuple[str, ...]) -> bytes:
    if not path.is_file():
        raise BuildError(f"缺少材质包产物: {path}")
    try:
        data = path.read_bytes()
        with zipfile.ZipFile(path) as zf:
            bad = zf.testzip()
            if bad is not None:
                raise BuildError(f"zip 校验失败: {path} ({bad})")
            names = set(zf.namelist())
            missing = [entry for entry in required_entries if entry not in names]
            if missing:
                raise BuildError(
                    f"{path} 缺少必要条目: {', '.join(missing)}"
                )
    except zipfile.BadZipFile as error:
        raise BuildError(f"不是有效的 zip: {path} ({error})") from error
    except OSError as error:
        raise BuildError(f"无法读取 {path}: {error}") from error
    return data


def run_pack_build(repo_root: Path) -> None:
    script = repo_root / "scripts" / "build-packs.py"
    try:
        result = subprocess.run(
            [sys.executable, str(script)],
            cwd=str(repo_root),
            check=False,
        )
    except OSError as error:
        raise BuildError(f"无法启动材质包构建脚本 {script}: {error}") from error
    if result.returncode != 0:
        raise BuildError(
            f"材质包构建失败（build-packs.py 退出码 {result.returncode}）"
        )


def prepare(repo_root: Path, dist: Path, output_dir: Path, lines: list[str]) -> tuple[str, int]:
    java_zip = dist / JAVA_ZIP_NAME
    geyser_zip = dist / GEYSER_ZIP_NAME
    mcpack = dist / "packs" / MCPACK_NAME
    mapping_source = (
        repo_root
        / "resource-packs"
        / "farming-bedrock"
        / "custom_mappings"
        / MAPPING_NAME
    )

    java_bytes = validate_zip(java_zip, ("pack.mcmeta",))
    validate_zip(geyser_zip, (
        f"custom_mappings/{MAPPING_NAME}",
        f"packs/{MCPACK_NAME}",
    ))
    mcpack_bytes = validate_zip(mcpack, ("manifest.json",))
    mapping_bytes = read_zip_entry(geyser_zip, f"custom_mappings/{MAPPING_NAME}")
    geyser_mcpack_bytes = read_zip_entry(geyser_zip, f"packs/{MCPACK_NAME}")
    if geyser_mcpack_bytes != mcpack_bytes:
        raise BuildError("Geyser ZIP 内的 mcpack 与独立 mcpack 不一致")
    try:
        mapping_file_bytes = mapping_source.read_bytes()
    except OSError as error:
        raise BuildError(f"无法读取映射源文件 {mapping_source}: {error}") from error
    if mapping_bytes != mapping_file_bytes:
        raise BuildError("Geyser ZIP 内的映射与源文件不一致")

    prepared = {
        JAVA_ZIP_REL: java_bytes,
        GEYSER_MCPACK_REL: mcpack_bytes,
        GEYSER_MAPPING_REL: mapping_bytes,
    }
    manifest_bytes = ("\n".join(lines) + "\n").encode("ascii")
    prepared["manifest.properties"] = manifest_bytes

    output_dir = output_dir.resolve()
    output_dir.parent.mkdir(parents=True, exist_ok=True)
    staging = Path(
        tempfile.mkdtemp(prefix=output_dir.name + ".tmp-", dir=output_dir.parent)
    )
    try:
        for relative, data in prepared.items():
            target = staging / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        # 准备阶段对源与待打包文件逐字节复核。
        for relative, data in prepared.items():
            if (staging / relative).read_bytes() != data:
                raise BuildError(f"准备后的 {relative} 与源文件不一致")
        staged_manifest: dict[str, str] = {}
        for line in (staging / "manifest.properties").read_text(
            encoding="ascii"
        ).splitlines():
            key, value = line.split("=", 1)
            staged_manifest[key] = value
        if staged_manifest.get("java.sha1") != sha1_hex(java_bytes):
            raise BuildError("清单 java.sha1 与 Java ZIP 不一致")
        if staged_manifest.get("java.size") != str(len(java_bytes)):
            raise BuildError("清单 java.size 与 Java ZIP 大小不一致")
        validate_zip(staging / JAVA_ZIP_REL, ("pack.mcmeta",))
        validate_zip(staging / GEYSER_MCPACK_REL, ("manifest.json",))

        if output_dir.exists():
            shutil.rmtree(output_dir)
        os.replace(staging, output_dir)
    except (OSError, BuildError):
        if staging.exists():
            shutil.rmtree(staging, ignore_errors=True)
        raise
    return sha1_hex(java_bytes), len(java_bytes)


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", required=True)
    parser.add_argument("--channel", default="development")
    parser.add_argument("--server-url", default="")
    parser.add_argument("--repository", default="")
    parser.add_argument("--tag", default="")
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    try:
        version = check_versions(REPO_ROOT)
        channel = (args.channel or "development").strip()
        release_url = resolve_release_url(
            channel, version, args.server_url, args.repository, args.tag
        )
        run_pack_build(REPO_ROOT)
        dist = REPO_ROOT / "dist"
        sha1 = sha1_hex((dist / JAVA_ZIP_NAME).read_bytes())
        size = (dist / JAVA_ZIP_NAME).stat().st_size
        lines = manifest_lines(channel, version, sha1, size, release_url)
        output_dir = Path(args.output_dir)
        prepared_sha1, prepared_size = prepare(
            REPO_ROOT, dist, output_dir, lines
        )
        if prepared_sha1 != sha1 or prepared_size != size:
            raise BuildError("准备后的 Java ZIP 与 dist 产物不一致")
        print(
            f"打包资源准备完成: channel={channel}, version={version}, "
            f"java.sha1={sha1}, java.size={size}, output={output_dir}"
        )
        return 0
    except BuildError as error:
        print(f"错误: {error}", file=sys.stderr)
        return 1
    except OSError as error:
        print(f"错误: 文件操作失败: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
