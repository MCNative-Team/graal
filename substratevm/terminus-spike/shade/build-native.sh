#!/bin/sh
# See build_native.py, which works on Linux, macOS and Windows.
exec python3 "$(dirname "$0")/build_native.py" "$@"
