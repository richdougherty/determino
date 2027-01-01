#!/bin/sh
# pack.sh DIRECTORY: after js/build.sh, js/target/determino-js-VERSION.tar.gz: an npm package, which `npm install FILE` takes too, with
# the licences from the directory (scripts/licences.py). Needs TypeScript's `tsc`, which writes the types from the comments in the code.
set -e
licences=$(cd "$1" && pwd)
cd "$(dirname "$0")"
version=$(sed -n 's/^version = "\(.*\)"/\1/p' ../Cargo.toml | head -1)
name=determino-js-$version
rm -rf "target/$name"
mkdir -p "target/$name"
cp -R determino.js node.js README.md pkg "$licences" "target/$name/"
sed "s/\"version\": \"0.0.0\"/\"version\": \"$version\"/" package.json > "target/$name/package.json"
${TSC:-tsc} --declaration --allowJs --emitDeclarationOnly --target es2022 --module nodenext --skipLibCheck \
  --outDir "target/$name" determino.js node.js
tar -czf "target/$name.tar.gz" -C target "$name"
echo "js/target/$name.tar.gz"
