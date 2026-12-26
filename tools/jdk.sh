#!/bin/bash
# jdk.sh KIND VERSION PROCESSOR DIRECTORY: the JDK that jdks.txt names so, its checksum checked, into DIRECTORY.
set -eu
line=$(grep "^$1 $2 $3 " "$(dirname "$0")/jdks.txt") || { echo "jdks.txt has no $1 $2 $3"; exit 1; }
read -r _ _ _ url sum <<< "$line"
file=$(mktemp)
curl -sSfL --retry 3 -o "$file" "$url"
echo "$sum  $file" | sha256sum -c --quiet
mkdir -p "$4"
tar -xzf "$file" -C "$4" --strip-components=1
rm "$file"
