#!/usr/bin/env python3
"""从 resource-packs/ 中的「源」重建 dist/ 下可发布的材质包。

设计要点：
  - git 里只保存解包后的 JSON / PNG / pack.mcmeta，zip 与 mcpack 都是生成物。
  - 固定时间戳 + 排序条目 + 固定权限位，保证同一份源得到可复现的产物。
  - 不改动 resource-packs/ 下的源文件（在临时目录中 staging）。
  - 产出后校验归档完整性与关键条目，不能只依赖“打包命令返回 0”。
仅使用 Python 标准库，无需安装 zip 命令行工具。
"""

import hashlib
import os
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
SRC = REPO_ROOT / "resource-packs"
DIST = REPO_ROOT / "dist"

FIXED_DT = (1980, 1, 1, 0, 0, 0)  # ZIP 允许的最早时间戳
FIXED_MTIME = 315532800  # 1980-01-01 00:00:00 UTC


def stage(src: Path, dest: Path) -> None:
    """把源文件复制到 staging 目录并统一时间戳。"""
    dest.mkdir(parents=True, exist_ok=True)
    for path in sorted(src.rglob("*")):
        if path.is_file():
            target = dest / path.relative_to(src)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, target)
            os.utime(target, (FIXED_MTIME, FIXED_MTIME))


def pack(stage_dir: Path, out: Path, required_entries: tuple[str, ...]) -> None:
    """把 staging 目录打成可复现的 zip，并做完整性校验。"""
    out.parent.mkdir(parents=True, exist_ok=True)
    files = sorted(p for p in stage_dir.rglob("*") if p.is_file())
    with zipfile.ZipFile(
        out, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9
    ) as zf:
        for path in files:
            info = zipfile.ZipInfo(
                path.relative_to(stage_dir).as_posix(), date_time=FIXED_DT
            )
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = 0o644 << 16
            with path.open("rb") as fh:
                zf.writestr(info, fh.read())
    try:
        with zipfile.ZipFile(out) as zf:
            bad = zf.testzip()
            if bad is not None:
                raise RuntimeError(f"zip 校验失败: {out} ({bad})")
            names = set(zf.namelist())
            missing = [entry for entry in required_entries if entry not in names]
            if missing:
                raise RuntimeError(f"zip 缺少必要条目: {out} ({', '.join(missing)})")
    except zipfile.BadZipFile as error:
        raise RuntimeError(f"不是有效的 zip: {out} ({error})") from error
    digest = hashlib.sha1(out.read_bytes()).hexdigest()
    print(
        f"生成 {out}  [{len(files)} 文件, {out.stat().st_size} bytes, sha1={digest}]"
    )


def main() -> int:
    java_src = SRC / "farming-java"
    bedrock_src = SRC / "farming-bedrock"
    for required in (
        java_src / "pack.mcmeta",
        bedrock_src / "packs" / "AeternumSeasons-Farming" / "manifest.json",
        bedrock_src / "custom_mappings" / "aeternumseasons-farming.json",
    ):
        if not required.is_file():
            print(f"找不到材质包源文件：{required}", file=sys.stderr)
            return 1

    try:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)

            # 1) Java 版资源包：pack.mcmeta / pack.png / assets/ 原样打包
            stage(java_src, tmp / "java")
            pack(
                tmp / "java",
                DIST / "AeternumSeasons-Farming.zip",
                ("pack.mcmeta",),
            )

            # 2) Bedrock 资源包：先把解包的源压成 .mcpack
            stage(bedrock_src / "packs" / "AeternumSeasons-Farming", tmp / "mcpack")
            mcpack = DIST / "packs" / "AeternumSeasons-Farming.mcpack"
            pack(tmp / "mcpack", mcpack, ("manifest.json",))

            # 3) Geyser 分发包：custom_mappings/ + packs/*.mcpack
            geyser = tmp / "geyser"
            stage(bedrock_src / "custom_mappings", geyser / "custom_mappings")
            bundled = geyser / "packs" / "AeternumSeasons-Farming.mcpack"
            bundled.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(mcpack, bundled)
            os.utime(bundled, (FIXED_MTIME, FIXED_MTIME))
            pack(
                geyser,
                DIST / "Geyser-Farming-2.0.zip",
                (
                    "custom_mappings/aeternumseasons-farming.json",
                    "packs/AeternumSeasons-Farming.mcpack",
                ),
            )
    except (OSError, RuntimeError, zipfile.BadZipFile) as error:
        print(f"材质包构建失败：{error}", file=sys.stderr)
        return 1

    print("全部材质包构建完成。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
