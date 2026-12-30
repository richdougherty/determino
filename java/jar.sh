#!/bin/sh
# jar.sh DIRECTORY [LICENCES]: makes java/target/determino.jar with the native libraries that are in there, each in a directory by
# its system and processor as Java names them, such as linux-amd64, and with the licences from the other. Needs a JDK from 17 on.
set -e
native=$(cd "$1" && pwd)
licences=${2:+$(cd "$2" && pwd)}
cd "$(dirname "$0")"
rm -rf target/classes
mkdir -p target/classes
javac --release 17 -Xlint:all -Werror -d target/classes $(find src/main/java -name '*.java')
cp -R "$native" target/classes/native
if [ -n "$licences" ]; then mkdir target/classes/META-INF && cp -R "$licences" target/classes/META-INF/licences; fi
printf "Automatic-Module-Name: nz.rd.determino\nImplementation-Title: determino\nImplementation-Version: %s\n" "$(sed -n "s/^version = \"\(.*\)\"/\1/p" ../Cargo.toml | head -1)" > target/manifest
jar --create --file target/determino.jar --manifest target/manifest -C target/classes .
