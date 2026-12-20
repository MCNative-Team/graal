#!/bin/sh
# See package.py, which works on Linux, macOS and Windows.
exec python3 "$(dirname "$0")/package.py" "$@"
