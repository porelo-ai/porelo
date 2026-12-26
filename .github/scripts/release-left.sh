#!/usr/bin/env bash
# Writes the files that are still to be uploaded into a file, one a line. A snapshot's version is this run's own, so
# that is all of them. Of a release it is what porelo-release finds missing: one that is there whole, or with other
# bytes, is refused. With --finish, for the upload alone, one that is there whole with the same bytes leaves nothing:
# its last upload arrived and the answer to it did not. Asked without a token.
#
#   release-left.sh [--finish] <channel> <file to write> <folder>...
set -euo pipefail
finish=no
if [ "$1" = --finish ]; then
    finish=yes
    shift
fi
channel=$1 list=$2
shift 2
. "${BASH_SOURCE[0]%/*}/publish-packages.sh"
versioned=$(publish_versioned "$channel" "$@")
if [ "$channel" != releases ]; then
    cut -d' ' -f1 <<<"$versioned" >"$list"
elif ! ./mvnw -B -q -s settings.xml -N exec:exec@release \
    -Drelease.args="artifactory left $(tr '\n' ' ' <<<"$versioned")" >"$list"; then
    if [ "$finish" = yes ] && publish_same "$versioned"; then
        : >"$list"
        echo "every file of this release is published with the same bytes: nothing is left to upload"
        exit 0
    fi
    # With -q, Maven's own complaint goes to standard output too.
    cat "$list" >&2
    echo "::error::this release cannot be uploaded" >&2
    exit 1
fi
[ -s "$list" ] || {
    echo "::error::no file to upload was named" >&2
    exit 1
}
echo "left to upload:"
cat "$list"
