#!/bin/sh
# Builds the library for this computer and a jar with it, java/target/determino.jar, and tests that; also makes the
# documentation. Needs Rust and a JDK from 17 on; the tests need one from 21 on in JAVA_HOME. PROFILE=release makes a faster
# one, in some minutes more.
set -e
cd "$(dirname "$0")"
profile=${PROFILE:-quick}
cargo build --manifest-path native/Cargo.toml --profile $profile --locked $PACKAGES
built=${CARGO_TARGET_DIR:-../target}/$profile
settings=$(java -XshowSettings:properties -version 2>&1 | tr -d '\r')
name=$(echo "$settings" | sed -n 's/^ *os.name = \([^ ]*\).*/\1/p' | tr 'A-Z' 'a-z')
arch=$(echo "$settings" | sed -n 's/^ *os.arch = //p')
rm -rf target/native
mkdir -p "target/native/$name-$arch"
for f in libdetermino_java.so libdetermino_java.dylib determino_java.dll; do
  if [ -f "$built/$f" ]; then cp "$built/$f" "target/native/$name-$arch/"; fi
done
sh jar.sh target/native
sh javadoc.sh
sh test.sh target/determino.jar
