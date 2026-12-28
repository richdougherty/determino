#!/bin/sh
# jdks.sh DIRECTORY: JDKs 21 and 25 for each system that is emulated, and 17 for Linux, unpacked there, and what names them for the
# tests. Of a JDK for another system than this computer's only the class files are read. And a JDK 21 for Linux on 32-bit x86.
set -eu
mkdir -p "$1"
for version in 17 21 25; do
  for system in linux mac windows; do
    if [ $version = 17 ] && [ $system != linux ]; then continue; fi
    at=$1/$system-$version
    if [ ! -d "$at" ]; then
      curl -fsSL --retry 5 -o "$at.archive" \
        "https://api.adoptium.net/v3/binary/latest/$version/ga/$system/x64/jdk/hotspot/normal/eclipse"
      mkdir "$at"
      # Git's shell on Windows has no unzip; `jar` does it too.
      if [ $system = windows ]; then
        if command -v unzip > /dev/null; then unzip -q "$at.archive" -d "$at"; else (cd "$at" && jar xf "$at.archive"); fi
      else
        tar xzf - -C "$at" < "$at.archive"
      fi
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
# Adoptium has none for 32 bits. BellSoft's stay where they are.
at=$1/linux32-21
if [ ! -d "$at" ]; then
  curl -fsSL --retry 5 -o "$at.archive" \
    "https://github.com/bell-sw/Liberica/releases/download/21.0.13.1+5/bellsoft-jdk21.0.13.1+5-linux-i586.tar.gz"
  mkdir "$at"
  # Without the licences, which are links that not every system can unpack. Nothing here reads them.
  tar xz --exclude '*/legal' -C "$at" < "$at.archive"
  rm "$at.archive"
fi
modules=$(find "$at" -path '*/lib/modules')
echo "JDK21_32=${modules%/lib/modules}"
