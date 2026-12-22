#!/usr/bin/env bash
# 便捷入口：见 scripts/build-packs.py
set -euo pipefail
exec python3 "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/build-packs.py" "$@"
