#!/bin/sh
# A program of two modules, one as a directory and one as a jar, and what a real JVM prints. Needs a JDK 21.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
rm -rf files && mkdir files
javac -g -d made --module-source-path src -m app,lib
mv made/app files/app
jar --create --file files/lib-1.2.jar --module-version 1.2 --date 2026-01-01T00:00:00Z -C made/lib .
rm -r made
# On the class path, which is the module path as well.
javac -g:lines -d files Uses.java Refused.java
javac -g:lines --patch-module lib=patch -p files -d files/patch patch/lib/Added.java
java -p files -m app/app.Main a b > real.txt
java -p files -m app/app.Main again >> real.txt
cd files
java -cp . -p . --add-modules lib --patch-module lib=patch Uses . > ../uses.txt
