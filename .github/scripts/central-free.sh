#!/usr/bin/env bash
# Refuses a release whose version Maven Central already holds for one of the artifacts a release publishes: a published
# version is never replaced, so the deployment would break off. Only a 404 for each artifact's pom lets it pass; an
# answer that says neither refuses it too. Asked without a token.
#
#   central-free.sh <version>
set -euo pipefail
version=$1
artifacts=(
    porelo-acceptance-kit
    porelo-agent-api
    porelo-agent-support
    porelo-bom
    porelo-build-api
    porelo-cpu-check
    porelo-ecosystem-api
    porelo-ffm-check
    porelo-wire
    porelo-wire-adapter
)
. "${BASH_SOURCE[0]%/*}/artifactory.sh"

answer=$(mktemp "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/central.XXXXXX")
trap 'rm -f "$answer"' EXIT
held=()
for artifact in "${artifacts[@]}"; do
    status=0
    code=$(art_read "https://repo.maven.apache.org/maven2/org/fuin/porelo/$artifact/$version/$artifact-$version.pom" \
        "$answer") || status=$?
    case $status:$code in
        0:404) ;;
        0:200) held+=("$artifact") ;;
        *)
            echo "::error::Maven Central could not be asked for $artifact $version${code:+: it answered HTTP $code}" >&2
            exit 1
            ;;
    esac
done
if [ "${#held[@]}" -gt 0 ]; then
    echo "::error::Maven Central holds version $version of ${held[*]} already; the release needs a higher version" >&2
    exit 1
fi
echo "Maven Central holds none of the ${#artifacts[@]} artifacts at $version"
