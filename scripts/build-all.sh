#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
"$ROOT/scripts/build-deb.sh"
"$ROOT/scripts/build-apk.sh"
"$ROOT/scripts/verify-packages.sh"
