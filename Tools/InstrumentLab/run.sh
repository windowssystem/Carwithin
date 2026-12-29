#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ ! -x .local/env/bin/python ]]; then
    python3 -m venv .local/env
    .local/env/bin/python -m pip install --only-binary=:all: av==15.1.0 Pillow==11.3.0
fi
if [[ ! -f .local/ikcp.dylib || App/ikcp.c -nt .local/ikcp.dylib || App/ikcp.h -nt .local/ikcp.dylib ]]; then
    clang -dynamiclib -O2 App/ikcp.c -o .local/ikcp.dylib
fi
exec .local/env/bin/python Tools/InstrumentLab/lab.py "$@"
