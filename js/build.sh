#!/bin/sh
# Builds determino as WebAssembly with its JavaScript, js/pkg, which js/determino.js uses. Needs Rust's target for it
# (rustup target add wasm32-unknown-unknown) and `wasm-bindgen` of the version in Cargo.lock. PROFILE=release makes a
# faster and smaller one, in some minutes more; `wasm-opt`, if it is there, makes that smaller still.
set -e
cd "$(dirname "$0")"
profile=${PROFILE:-quick}
target=wasm32-unknown-unknown
version=$(sed -n '/^name = "wasm-bindgen"$/{n;s/version = "\(.*\)"/\1/p;}' ../Cargo.lock)
bindgen=${WASM_BINDGEN:-wasm-bindgen}
if [ "$($bindgen --version 2>/dev/null)" != "wasm-bindgen $version" ]; then
  echo "js/build.sh needs wasm-bindgen $version: cargo install wasm-bindgen-cli --version $version --locked" >&2
  exit 1
fi
cargo build --manifest-path Cargo.toml --profile "$profile" --locked --target $target
built=${CARGO_TARGET_DIR:-../target}/$target/$profile/determino_js.wasm
"$bindgen" --target web --out-dir pkg "$built" --remove-producers-section
if [ "$profile" = release ] && command -v wasm-opt >/dev/null; then
  wasm-opt -O3 --all-features -o pkg/small.wasm pkg/determino_js_bg.wasm && mv pkg/small.wasm pkg/determino_js_bg.wasm
fi
ls -l pkg
