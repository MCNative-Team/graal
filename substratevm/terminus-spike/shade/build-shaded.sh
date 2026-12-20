#!/bin/sh
# See build_shaded.py, which works on Linux, macOS and Windows.
exec python3 "$(dirname "$0")/build_shaded.py" "$@"
