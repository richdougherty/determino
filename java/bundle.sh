#!/bin/sh
# bundle.sh REPOSITORY KEY: signs what maven.sh put into the directory, with this key of GnuPG's, and makes target/central-VERSION.zip,
# the file that Maven Central takes for a deployment. It uploads nothing.
set -e
repository=$(cd "$1" && pwd)
key=${2:?the id of a key for the signature}
cd "$(dirname "$0")"
mkdir -p target
version=$(sed -n 's/^version = "\(.*\)"/\1/p' ../Cargo.toml | head -1)
at=nz/rd/determino/determino/$version
bundle=$(pwd)/target/central-$version.zip
cd "$repository"
rm -f "$at"/*.asc "$bundle"
for f in "$at/determino-$version".pom "$at/determino-$version".jar "$at/determino-$version"-*.jar; do
  gpg --batch --yes --local-user "$key" --armor --detach-sign "$f"
  gpg --batch --verify "$f.asc" "$f" 2>/dev/null
done
jar --create --no-manifest --file "$bundle" "$at"
echo "java/target/central-$version.zip"
