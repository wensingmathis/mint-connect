#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
PYTHON=${PYTHON:-python3}
cd "$ROOT"
PYTHONPATH="$ROOT/linux${PYTHONPATH:+:$PYTHONPATH}" "$PYTHON" -m pytest -q linux/tests
