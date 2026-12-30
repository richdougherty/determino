#!/bin/sh
# maven.sh DIRECTORY: puts target/determino.jar there as a Maven repository has it, nz.rd.determino:determino, with its pom, its
# sources, its documentation, and a sum for each file. Needs a JDK from 17 on. Signing and publishing are left to whoever does it.
set -e
mkdir -p "$1"
to=$(cd "$1" && pwd)
cd "$(dirname "$0")"
version=$(sed -n 's/^version = "\(.*\)"/\1/p' ../Cargo.toml | head -1)
at=$to/nz/rd/determino/determino/$version
name=$at/determino-$version
rm -rf target/javadoc
mkdir -p "$at" target/javadoc
cp target/determino.jar "$name.jar"
sed "s/@VERSION@/$version/" pom.xml > "$name.pom"
jar --create --file "$name-sources.jar" -C src/main/java . -C .. LICENSE -C .. NOTICE
javadoc -quiet -Xdoclint:all,-missing -Werror --release 17 -d target/javadoc -sourcepath src/main/java -subpackages nz.rd.determino \
  -windowtitle "determino $version" -doctitle "determino $version"
jar --create --file "$name-javadoc.jar" -C target/javadoc .
cd "$at"
for f in determino-"$version"*; do
  case $f in *.sha1 | *.md5 | *.sha256) continue ;; esac
  for sum in md5 sha1 sha256; do "${sum}sum" "$f" | cut -d ' ' -f 1 > "$f.$sum"; done
done
echo "nz.rd.determino:determino:$version is in $to"
