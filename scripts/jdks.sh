#!/bin/sh
# jdks.sh DIRECTORY: JDKs 21 and 25 for each system that is emulated, unpacked there, and what names them for the tests. Of a JDK for
# another system than this computer's only the class files are read.
set -eu
mkdir -p "$1"
for version in 21 25; do
  for system in linux mac windows; do
    at=$1/$system-$version
    if [ ! -d "$at" ]; then
      curl -fsSL --retry 5 -o "$at.archive" \
        "https://api.adoptium.net/v3/binary/latest/$version/ga/$system/x64/jdk/hotspot/normal/eclipse"
      mkdir "$at"
      if [ $system = windows ]; then unzip -q "$at.archive" -d "$at"; else tar xzf - -C "$at" < "$at.archive"; fi
      rm "$at.archive"
    fi
    modules=$(find "$at" -path '*/lib/modules')
    home=${modules%/lib/modules}
    case $system in
      linux) echo "LINUX_JDK$version=$home" ;;
      mac) echo "JDK${version}_MAC=$home" ;;
      windows) echo "JDK${version}_WINDOWS=$home" ;;
    esac
  done
done
