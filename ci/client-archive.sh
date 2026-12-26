#!/usr/bin/env bash
# Packs porelo-client for the system it runs on and checks the archive by starting what it holds:
#   client-archive.sh <version> <native program> <third-party notices> <folder for the archive>
set -euo pipefail

usage='usage: client-archive.sh <version> <native program> <third-party notices> <folder for the archive>'
version=${1:?$usage} program=${2:?$usage} notices=${3:?$usage} into=${4:?$usage}
root=$(cd "$(dirname "$0")/.." && pwd)
for each in "$program" "$notices"; do
    [ -s "$each" ] || {
        echo "::error::nothing at $each to pack"
        exit 1
    }
done
mkdir -p "$into"
into=$(cd "$into" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/in/licenses" "$work/out"
cp "$root/LICENSE" "$work/in/licenses/LICENSE"
cp "$root/wire/LICENSE" "$work/in/licenses/LICENSE.Apache-2.0"
cp "$notices" "$work/in/licenses/THIRD-PARTY-NOTICES"

case "$(uname -s) $(uname -m)" in
"Darwin arm64")
    name=porelo-client-$version-macos-arm64.tar.gz
    install -m 0755 "$program" "$work/in/porelo-client"
    # Without the files macOS lays beside others for their attributes.
    COPYFILE_DISABLE=1 tar -czf "$into/$name" -C "$work/in" licenses porelo-client
    tar -xzf "$into/$name" -C "$work/out"
    started=$work/out/porelo-client
    ;;
MINGW*" x86_64" | MSYS*" x86_64")
    name=porelo-client-$version-windows-x64.zip
    cp "$program" "$work/in/porelo-client.exe"
    # Git Bash has no zip, and Windows' own tar writes and opens one.
    tar=$(cygpath -u "$SYSTEMROOT")/System32/tar.exe
    "$tar" -a -cf "$(cygpath -m "$into/$name")" -C "$(cygpath -m "$work/in")" licenses porelo-client.exe
    "$tar" -xf "$(cygpath -m "$into/$name")" -C "$(cygpath -m "$work/out")"
    started=$work/out/porelo-client.exe
    ;;
*)
    echo "::error::porelo-client is packed for macOS on arm64 and Windows on x86-64, not for $(uname -s) $(uname -m)"
    exit 1
    ;;
esac

cmp "$program" "$started"
diff -r "$work/in/licenses" "$work/out/licenses"
"$started" --version
echo "packed $into/$name"
