#!/bin/sh
# Makes the documentation in target/javadoc. A link to something that doesn't exist fails it.
set -e
cd "$(dirname "$0")"
version=$(sed -n 's/^version = "\(.*\)"/\1/p' ../Cargo.toml | head -1)
rm -rf target/javadoc
mkdir -p target/javadoc
javadoc -quiet -Xdoclint:all,-missing -Werror --release 17 -d target/javadoc -sourcepath src/main/java -subpackages nz.rd.determino \
  -windowtitle "determino $version" -doctitle "determino $version"
