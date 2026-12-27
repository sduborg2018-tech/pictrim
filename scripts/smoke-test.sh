#!/usr/bin/env bash
# Runs the real app on the emulator. See smoke_test.py for what is checked.
python3 "$(dirname "$0")/smoke_test.py" "$1"
