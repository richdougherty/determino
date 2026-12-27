#!/bin/sh
# Builds the library for this computer and a jar with it, java/target/determino.jar, and tests that. Needs Rust and a JDK
# from 17 on; the tests need one from 21 on in JAVA_HOME. PROFILE=release makes a faster one, in some minutes more.
set -e
cd "$(dirname "$0")"
profile=${PROFILE:-quick}
cargo build --profile $profile --locked
built=${CARGO_TARGET_DIR:-../target}/$profile
rm -rf target/classes target/tests
mkdir -p target/classes target/tests
javac --release 17 -Xlint:all -Werror -d target/classes $(find java -name '*.java')
settings=$(java -XshowSettings:properties -version 2>&1 | tr -d '\r')
name=$(echo "$settings" | sed -n 's/^ *os.name = \([^ ]*\).*/\1/p' | tr 'A-Z' 'a-z')
arch=$(echo "$settings" | sed -n 's/^ *os.arch = //p')
mkdir -p "target/classes/native/$name-$arch"
for f in libdetermino_java.so libdetermino_java.dylib determino_java.dll; do
  if [ -f "$built/$f" ]; then cp "$built/$f" "target/classes/native/$name-$arch/"; fi
done
jar --create --file target/determino.jar -C target/classes .
javac -cp target/determino.jar -d target/tests test/WorldTest.java
# On Windows: a path as Java knows it, and another sign between two of them.
guests=$(cd ../guests/classes && { pwd -W 2>/dev/null || pwd; })
if [ "$name" = windows ]; then between=";"; else between=:; fi
java -Dguests="$guests" -cp "target/determino.jar${between}target/tests" WorldTest
