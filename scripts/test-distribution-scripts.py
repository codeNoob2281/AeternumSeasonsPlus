#!/usr/bin/env python3
"""分发相关 Python 脚本的纯逻辑单元测试（不触发真实仓库的材质包构建）。

运行：python scripts/test-distribution-scripts.py
只依赖 Python 标准库；测试临时目录与临时归档，不改动 dist/ 或 target/。
"""

import argparse
import contextlib
import hashlib
import importlib.util
import io
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parent


def load_script(name: str):
    path = SCRIPTS_DIR / name
    spec = importlib.util.spec_from_file_location(
        "dist_script_" + name.replace("-", "_").replace(".py", ""), path
    )
    if spec is None or spec.loader is None:
        raise RuntimeError(f"无法加载脚本: {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def zip_from(entries: dict[str, bytes]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name in sorted(entries):
            zf.writestr(name, entries[name])
    return buffer.getvalue()


def parse_args(**overrides: str) -> argparse.Namespace:
    values = {
        "jar": "",
        "java_zip": "",
        "geyser_zip": "",
        "mcpack": "",
        "channel": "development",
        "version": "",
        "tag": "",
        "repository": "",
        "server_url": "",
    }
    values.update(overrides)
    return argparse.Namespace(**values)


class PrepareScriptTest(unittest.TestCase):
    def setUp(self) -> None:
        self.module = load_script("prepare-pack-resources.py")

    def test_development_has_no_release_url(self) -> None:
        self.assertIsNone(
            self.module.resolve_release_url(
                "development", "5.0.0", "", "", ""
            )
        )

    def test_release_url_template_and_stripped_trailing_slash(self) -> None:
        url = self.module.resolve_release_url(
            "release",
            "5.0.0",
            "https://github.com/",
            "codeNoob2281/AeternumSeasonsPlus",
            "v5.0.0-release",
        )
        self.assertEqual(
            "https://github.com/codeNoob2281/AeternumSeasonsPlus/"
            "releases/download/v5.0.0-release/AeternumSeasons-Farming.zip",
            url,
        )

    def test_release_rejects_bad_coordinates(self) -> None:
        bad = [
            ("v5.0.1-release", "https://github.com", "o/r"),
            ("v5.0.0-release", "", "o/r"),
            ("v5.0.0-release", "ftp://github.com", "o/r"),
            ("v5.0.0-release", "https://github.com", "no-slash"),
            ("v5.0.0-release", "https://github.com/path", "o/r"),
        ]
        for tag, server, repo in bad:
            with self.subTest(tag=tag, server=server, repo=repo):
                with self.assertRaises(self.module.BuildError):
                    self.module.resolve_release_url(
                        "release", "5.0.0", server, repo, tag
                    )

    def test_unknown_channel_rejected(self) -> None:
        with self.assertRaises(self.module.BuildError):
            self.module.resolve_release_url(
                "beta", "5.0.0", "https://github.com", "o/r", "v5.0.0-release"
            )

    def test_manifest_lines(self) -> None:
        sha1 = "0" * 40
        dev = self.module.manifest_lines("development", "5.0.0", sha1, 123, None)
        self.assertIn("channel=development", dev)
        self.assertFalse(any(line.startswith(("tag=", "java.url=")) for line in dev))
        with self.assertRaises(self.module.BuildError):
            self.module.manifest_lines(
                "development", "5.0.0", sha1, 123, "https://example.com/a.zip"
            )
        release = self.module.manifest_lines(
            "release", "5.0.0", sha1, 123, "https://example.com/a.zip"
        )
        self.assertIn("channel=release", release)
        self.assertIn("tag=v5.0.0-release", release)
        self.assertIn("java.url=https://example.com/a.zip", release)
        with self.assertRaises(self.module.BuildError):
            self.module.manifest_lines("release", "5.0.0", sha1, 123, None)


class BuildPacksScriptTest(unittest.TestCase):
    def setUp(self) -> None:
        self.module = load_script("build-packs.py")
        self.temp = tempfile.TemporaryDirectory()
        root = Path(self.temp.name)
        self.old_src = self.module.SRC
        self.old_dist = self.module.DIST
        self.module.SRC = root / "source"
        self.module.DIST = root / "dist"
        src = self.module.SRC
        (src / "farming-java").mkdir(parents=True)
        (src / "farming-java" / "pack.mcmeta").write_text(
            '{"pack":{"pack_format":34,"description":"test"}}', encoding="utf-8"
        )
        bedrock = src / "farming-bedrock"
        (bedrock / "packs" / "AeternumSeasons-Farming").mkdir(parents=True)
        (bedrock / "packs" / "AeternumSeasons-Farming" / "manifest.json").write_text(
            '{"header":{"name":"test"}}', encoding="utf-8"
        )
        mapping = bedrock / "custom_mappings"
        mapping.mkdir(parents=True)
        self.mapping_file = mapping / "aeternumseasons-farming.json"
        self.mapping_file.write_text('{"mapping":[]}', encoding="utf-8")

    def tearDown(self) -> None:
        self.module.SRC = self.old_src
        self.module.DIST = self.old_dist
        self.temp.cleanup()

    def test_builds_three_validated_artifacts(self) -> None:
        stdout = io.StringIO()
        with contextlib.redirect_stdout(stdout):
            code = self.module.main()
        self.assertEqual(0, code)
        dist = self.module.DIST
        java_zip = dist / "AeternumSeasons-Farming.zip"
        geyser_zip = dist / "Geyser-Farming-2.0.zip"
        mcpack = dist / "packs" / "AeternumSeasons-Farming.mcpack"
        self.assertTrue(java_zip.is_file())
        self.assertTrue(geyser_zip.is_file())
        self.assertTrue(mcpack.is_file())
        with zipfile.ZipFile(java_zip) as zf:
            self.assertIn("pack.mcmeta", zf.namelist())
            self.assertEqual(0, len(zf.namelist()) - 1)
        with zipfile.ZipFile(geyser_zip) as zf:
            self.assertEqual(
                zf.read("packs/AeternumSeasons-Farming.mcpack"),
                mcpack.read_bytes(),
            )
            self.assertEqual(
                zf.read("custom_mappings/aeternumseasons-farming.json"),
                self.mapping_file.read_bytes(),
            )
        with zipfile.ZipFile(mcpack) as zf:
            self.assertIn("manifest.json", zf.namelist())

    def test_missing_mapping_fails_without_silent_stale_output(self) -> None:
        self.mapping_file.unlink()
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            code = self.module.main()
        self.assertEqual(1, code)
        self.assertIn("找不到材质包源文件", stderr.getvalue())
        self.assertFalse((self.module.DIST / "AeternumSeasons-Farming.zip").exists())


class VerifyJarScriptTest(unittest.TestCase):
    VERSION = "5.0.0"
    MAPPING = b'{"mapping":[]}'

    def setUp(self) -> None:
        self.module = load_script("verify-jar.py")
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.java_zip = zip_from({"pack.mcmeta": b'{"pack":{}}'})
        self.SHA1 = hashlib.sha1(self.java_zip).hexdigest()
        self.mcpack = zip_from({"manifest.json": b'{"header":{}}'})
        self.geyser_zip = zip_from(
            {
                "custom_mappings/aeternumseasons-farming.json": self.MAPPING,
                "packs/AeternumSeasons-Farming.mcpack": self.mcpack,
            }
        )
        self.java_path = self.root / "AeternumSeasons-Farming.zip"
        self.geyser_path = self.root / "Geyser-Farming-2.0.zip"
        self.mcpack_path = self.root / "AeternumSeasons-Farming.mcpack"
        self.java_path.write_bytes(self.java_zip)
        self.geyser_path.write_bytes(self.geyser_zip)
        self.mcpack_path.write_bytes(self.mcpack)

    def tearDown(self) -> None:
        self.temp.cleanup()

    def make_jar(self, manifest: str) -> Path:
        jar = zip_from(
            {
                "plugin.yml": f'name: AeternumSeasons\nversion: "{self.VERSION}"\n'.encode(),
                "resourcepack.yml": b"resource_pack:\n  enabled: true\n",
                "resourcepacks/manifest.properties": manifest.encode(),
                "resourcepacks/java/AeternumSeasons-Farming.zip": self.java_zip,
                "resourcepacks/geyser/AeternumSeasons-Farming.mcpack": self.mcpack,
                "resourcepacks/geyser/aeternumseasons-farming.json": self.MAPPING,
            }
        )
        path = self.root / "AeternumSeasons-5.0.0.jar"
        path.write_bytes(jar)
        return path

    def dev_manifest(self) -> str:
        return (
            "schema=1\n"
            "channel=development\n"
            f"version={self.VERSION}\n"
            f"java.sha1={self.SHA1}\n"
            f"java.size={len(self.java_zip)}\n"
        )

    def release_manifest(self, url: str, tag: str = "v5.0.0-release") -> str:
        return (
            "schema=1\n"
            "channel=release\n"
            f"version={self.VERSION}\n"
            f"tag={tag}\n"
            f"java.url={url}\n"
            f"java.sha1={self.SHA1}\n"
            f"java.size={len(self.java_zip)}\n"
        )

    def args(self, jar: Path, **overrides: str) -> argparse.Namespace:
        base = {
            "jar": str(jar),
            "java_zip": str(self.java_path),
            "geyser_zip": str(self.geyser_path),
            "mcpack": str(self.mcpack_path),
        }
        base.update(overrides)
        return parse_args(**base)

    def test_valid_development_jar_passes(self) -> None:
        jar = self.make_jar(self.dev_manifest())
        message = self.module.verify(self.args(jar))
        self.assertIn("校验通过", message)

    def test_development_manifest_with_release_fields_fails(self) -> None:
        jar = self.make_jar(
            self.dev_manifest() + "tag=v5.0.0-release\n"
        )
        with self.assertRaises(self.module.VerifyError):
            self.module.verify(self.args(jar))

    def test_external_jar_mismatch_fails(self) -> None:
        jar = self.make_jar(self.dev_manifest())
        self.java_path.write_bytes(zip_from({"pack.mcmeta": b"different"}))
        with self.assertRaises(self.module.VerifyError):
            self.module.verify(self.args(jar))

    def test_valid_release_jar_passes_and_wrong_tag_fails(self) -> None:
        url = (
            "https://github.com/o/r/releases/download/"
            "v5.0.0-release/AeternumSeasons-Farming.zip"
        )
        jar = self.make_jar(self.release_manifest(url))
        release_args = {
            "channel": "release",
            "version": self.VERSION,
            "tag": "v5.0.0-release",
            "repository": "o/r",
            "server_url": "https://github.com",
        }
        self.assertIn("校验通过", self.module.verify(self.args(jar, **release_args)))
        release_args["tag"] = "v5.0.1-release"
        with self.assertRaises(self.module.VerifyError):
            self.module.verify(self.args(jar, **release_args))

if __name__ == "__main__":
    unittest.main(verbosity=2)
