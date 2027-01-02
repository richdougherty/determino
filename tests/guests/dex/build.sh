#!/bin/sh
# build.sh FOLDER GUEST...: makes DEX files of guests, one for each class, under the names of class files.
# R8 is r8.jar of https://android.googlesource.com/platform/prebuilts/r8 (8.10.13-dev made those here).
set -e
cd "$(dirname "$0")/../classes"
to=$1; shift
out=$(mktemp -d)
for guest; do
  "$JAVA_HOME/bin/java" -cp "$R8" com.android.tools.r8.D8 --min-api 36 --lib "$JAVA_HOME" --file-per-class --output "$out" \
    $(find . -name "$guest.class" -o -name "$guest\$*.class")
done
(cd "$out" && find . -name '*.dex') | while read -r f; do mkdir -p "$to/$(dirname "$f")"; mv "$out/$f" "$to/${f%.dex}.class"; done
rm -r "$out"
