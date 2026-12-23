#!/bin/sh
set -eu
cd "$(dirname "$0")"
if [ ! -x python/.venv/bin/python ]; then
  echo '请先在 python 目录执行 uv sync --locked'
  exit 1
fi
exec python/.venv/bin/python -I python/examples/first_install_7.py --resume
