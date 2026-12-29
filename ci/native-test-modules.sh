#!/bin/sh
# The modules with native tests of their own that one of several runners takes: native-test-modules.sh <part> <parts>
# prints them as Maven's -pl reads them. Every pom that turns its native tests on is dealt out in turn, so a new module
# needs no list. Run from the tree's root.
set -eu
part=$1
parts=$2
[ "$part" -ge 1 ] && [ "$part" -le "$parts" ]
modules=$(git grep -l '<porelo.native.test.skip>false</porelo.native.test.skip>' -- '*/pom.xml' |
    sed 's|/pom.xml$||' | LC_ALL=C sort | awk -v part="$part" -v parts="$parts" 'NR % parts == part % parts' | paste -sd, -)
[ -n "$modules" ] || {
    echo "no module with native tests falls to part $part of $parts" >&2
    exit 1
}
echo "$modules"
