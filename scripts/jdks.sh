#!/bin/sh
# jdks.sh DIRECTORY: JDKs 21 and 25 for each system that is emulated, and 17 for Linux, unpacked there, and what names them for the
# tests. Of a JDK for another system than this computer's only the class files are read. And a JDK 21 for Linux on 32-bit x86,
# and IBM Semeru JDKs, whose class library is OpenJ9's.
set -eu
mkdir -p "$1"
for version in 17 21 25; do
  for system in linux mac windows; do
    if [ $version = 17 ] && [ $system != linux ]; then continue; fi
    at=$1/$system-$version
    if [ ! -d "$at" ]; then
      curl -fsSL --retry 5 --retry-all-errors -o "$at.archive" \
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
# The next JDK, in the one build that the tests know. It can be downloaded for some months only; without it they are left out.
at=$1/linux-28
if [ ! -d "$at" ] && curl -fsSL --retry 5 -o "$at.archive" \
  "https://download.java.net/java/early_access/jdk28/29/GPL/openjdk-28-ea+29_linux-x64_bin.tar.gz"; then
  mkdir "$at"
  tar xz --exclude '*/legal' -C "$at" < "$at.archive"
  rm "$at.archive"
fi
if [ -d "$at" ]; then
  modules=$(find "$at" -path '*/lib/modules')
  echo "JDK28=${modules%/lib/modules}"
fi
# Adoptium has none for 32 bits. BellSoft's stay where they are.
at=$1/linux32-21
if [ ! -d "$at" ]; then
  curl -fsSL --retry 5 --retry-all-errors -o "$at.archive" \
    "https://github.com/bell-sw/Liberica/releases/download/21.0.13.1+5/bellsoft-jdk21.0.13.1+5-linux-i586.tar.gz"
  mkdir "$at"
  # Without the licences, which are links that not every system can unpack. Nothing here reads them.
  tar xz --exclude '*/legal' -C "$at" < "$at.archive"
  rm "$at.archive"
fi
modules=$(find "$at" -path '*/lib/modules')
echo "JDK21_32=${modules%/lib/modules}"
# The versions that the expected output was made with.
for release in 17.0.21.0 21.0.13.0 25.0.5.0; do
  version=${release%%.*}
  at=$1/semeru-$version
  if [ ! -d "$at" ]; then
    curl -fsSL --retry 5 --retry-all-errors -o "$at.archive" \
      "https://github.com/ibmruntimes/semeru$version-binaries/releases/download/jdk-$release/ibm-semeru-open-jdk_x64_linux_$release.tar.gz"
    mkdir "$at"
    tar xz --exclude '*/legal' -C "$at" < "$at.archive"
    rm "$at.archive"
  fi
  modules=$(find "$at" -path '*/lib/modules')
  echo "SEMERU$version=${modules%/lib/modules}"
done
