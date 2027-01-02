#!/usr/bin/env python3
"""发布后用无鉴权 HTTP 请求验证公开 Java ZIP 附件。

跟随重定向，校验状态码、实际内容、ZIP 完整性与 SHA-1；有限次重试。
"""

import argparse
import hashlib
import io
import sys
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path
from urllib.parse import urlsplit


class CheckError(RuntimeError):
    """单次下载校验失败。"""


def sha1_hex(data: bytes) -> str:
    return hashlib.sha1(data).hexdigest()


def check_once(url: str, expected_zip: bytes, expected_sha1: str, expected_size: int) -> str:
    request = urllib.request.Request(
        url,
        headers={
            "User-Agent": "AeternumSeasons-release-verifier",
            "Accept": "application/zip, application/octet-stream, */*",
        },
        method="GET",
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            status = response.status
            final_url = response.geturl()
            content_length = response.headers.get("Content-Length")
            body = response.read()
    except urllib.error.HTTPError as error:
        raise CheckError(f"HTTP {error.code} {error.reason}") from error
    except (urllib.error.URLError, OSError) as error:
        raise CheckError(f"请求失败: {error}") from error

    if status != 200:
        raise CheckError(f"期望 HTTP 200，实际 {status}")
    initial_scheme = urlsplit(url).scheme
    final_scheme = urlsplit(final_url).scheme
    if final_scheme not in ("http", "https"):
        raise CheckError(f"重定向后的最终地址不是 HTTP(S): {final_url}")
    if initial_scheme == "https" and final_scheme != "https":
        raise CheckError(f"HTTPS 下载被降级到非 HTTPS: {final_url}")
    if content_length is not None:
        try:
            declared = int(content_length)
        except ValueError as error:
            raise CheckError(f"无效的 Content-Length: {content_length!r}") from error
        if declared != len(body):
            raise CheckError(
                f"Content-Length {declared} 与实际正文大小 {len(body)} 不一致"
            )
    if len(body) != expected_size:
        raise CheckError(
            f"实际正文大小 {len(body)} 与期望 {expected_size} 不一致"
        )
    actual_sha1 = sha1_hex(body)
    if actual_sha1 != expected_sha1:
        raise CheckError(
            f"实际 SHA-1 {actual_sha1} 与期望 {expected_sha1} 不一致"
        )
    if body != expected_zip:
        raise CheckError("下载内容与本地构建的 Java ZIP 不是逐字节相同")
    try:
        with zipfile.ZipFile(io.BytesIO(body)) as zf:
            bad = zf.testzip()
            if bad is not None:
                raise CheckError(f"下载的 ZIP 校验失败: {bad}")
            if "pack.mcmeta" not in zf.namelist():
                raise CheckError("下载的 ZIP 根目录缺少 pack.mcmeta")
    except zipfile.BadZipFile as error:
        raise CheckError(f"下载内容不是有效 ZIP: {error}") from error
    return (
        f"公开下载校验通过: status=200, bytes={len(body)}, "
        f"sha1={actual_sha1}, final_url={final_url}"
    )


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True)
    parser.add_argument("--expected-zip", required=True)
    parser.add_argument("--retries", type=int, default=5)
    parser.add_argument("--delay", type=float, default=3.0)
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    if args.retries < 1:
        print("错误: --retries 必须 >= 1", file=sys.stderr)
        return 1
    try:
        expected_zip = Path(args.expected_zip).read_bytes()
    except OSError as error:
        print(f"错误: 无法读取期望的 ZIP: {error}", file=sys.stderr)
        return 1
    expected_sha1 = sha1_hex(expected_zip)
    expected_size = len(expected_zip)
    last_error = ""
    for attempt in range(1, args.retries + 1):
        try:
            print(
                check_once(
                    args.url,
                    expected_zip,
                    expected_sha1,
                    expected_size,
                )
            )
            return 0
        except CheckError as error:
            last_error = str(error)
            print(
                f"公开下载校验第 {attempt}/{args.retries} 次失败: {last_error}",
                file=sys.stderr,
            )
            if attempt < args.retries:
                time.sleep(args.delay * (2 ** (attempt - 1)))
    print(
        f"公开下载校验最终失败（{last_error}）；暂不部署。",
        file=sys.stderr,
    )
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
