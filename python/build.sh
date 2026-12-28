#!/bin/sh
# Builds the extension and puts it beside the Python code, so that this directory on PYTHONPATH is enough to use it.
# To install determino instead: pip install ./python
set -e
cd "$(dirname "$0")"
profile=${PROFILE:-quick}
cargo build --profile $profile --locked $PACKAGES
target=${CARGO_TARGET_DIR:-../target}
if [ -f "$target/$profile/_determino.dll" ]; then cp "$target/$profile/_determino.dll" determino/_determino.pyd; fi
# Moved into place: a program that uses the old one goes on with it.
for f in "$target/$profile/lib_determino.so" "$target/$profile/lib_determino.dylib"; do
  if [ -f "$f" ]; then cp "$f" determino/.new.so && mv determino/.new.so determino/_determino.abi3.so; fi
done
