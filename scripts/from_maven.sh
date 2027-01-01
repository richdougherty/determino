#!/bin/sh
# from_maven.sh PATH SHA256 FILE: fetches a file of Maven Central's, for the workflows. Their runners share addresses with many
# others, whom Maven Central refuses for minutes at a time (429), so Google's copy of it is asked too, and first.
set -eu
path=$1 sum=$2 file=$3
for wait in 2 10 30 60 120 0; do
  for from in https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2; do
    if curl -sSfL --max-time 120 -o "$file" "$from/$path"; then
      got=$( (sha256sum "$file" 2> /dev/null || shasum -a 256 "$file") | tr -d '\\' | cut -d ' ' -f 1)
      [ "$got" = "$sum" ] && exit 0
      echo "$from/$path has the checksum $got" >&2
    fi
  done
  sleep "$wait"
done
echo "$path can't be fetched" >&2
exit 1
