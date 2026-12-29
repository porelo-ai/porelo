# shellcheck shell=bash
# Publishes the archives of porelo-client for macOS and Windows: into a folder of the build's version, never replaced,
# with one pointer for each system that names the newest build and is written last. Sourced, not run; needs jq and
# JF_URL, and for client_publish JF_ACCESS_TOKEN and GITHUB_REF.

. "${BASH_SOURCE[0]%/*}/artifactory.sh" || return 1

client_repository=porelo-files

# client_version RUN: the version of this build, the pom's with the run's number in a snapshot's.
client_version() {
    local version
    version=$(sed -n 's|^    <version>\(.*\)</version>$|\1|p' pom.xml | head -n 1)
    [ -n "$version" ] || {
        echo "::error::no version in pom.xml" >&2
        return 1
    }
    case $version in
    *-SNAPSHOT) echo "${version%-SNAPSHOT}-snapshot.$1" ;;
    *) echo "$version" ;;
    esac
}

# client_may CHANNEL VERSION REF: whether this version may go into this channel from here: into the snapshots only a build of
# main whose pom says -SNAPSHOT, into the releases only the pom's own version from its tag.
client_may() {
    local pom
    pom=$(sed -n 's|^    <version>\(.*\)</version>$|\1|p' pom.xml | head -n 1)
    case $1:$pom in
    snapshots:*-SNAPSHOT)
        [[ $3 != refs/heads/main || $2 != "${pom%-SNAPSHOT}"-snapshot.* ]] || return 0
        ;;
    releases:*-SNAPSHOT) ;;
    releases:?*) [[ $3 != "refs/tags/v$pom" || $2 != "$pom" ]] || return 0 ;;
    esac
    echo "::error::$2 from $3 may not go to the channel '$1', with $pom in the pom"
    return 1
}

# client_release NEEDS: refuses a release unless every job it waits for passed. NEEDS is GitHub's 'needs' as JSON; a job
# that is missing there was not waited for. The legs may be taken from a proof, with the binaries built on the runner.
client_release() {
    local job result red=0
    for job in checks build build-arm64 packages-arm64 native-tests legs gvisor-legs client-macos client-windows; do
        result=$(jq -r --arg job "$job" '
            if $job == "legs" and .proven.outputs.proven == "yes" and .native.result == "success" then "success"
            else .[$job].result // "not waited for" end' <<<"$1") || return 1
        [ "$result" = success ] || {
            echo "::error::a release waits for the job $job, which is: $result"
            red=1
        }
    done
    return "$red"
}

client_archive() { # <version> <system>: the name of its archive
    case $2 in
    macos-arm64) echo "porelo-client-$1-$2.tar.gz" ;;
    windows-x64) echo "porelo-client-$1-$2.zip" ;;
    *)
        echo "::error::no archive is published for '$2'" >&2
        return 1
        ;;
    esac
}

# client_publish CHANNEL VERSION COMMIT FOLDER SYSTEM: uploads the archive of one system and its SHA-256, reads the archive
# back as anybody does, then moves that system's pointer. A file that is there with the same bytes is left; one with other
# bytes ends it before anything is uploaded.
client_publish() {
    local channel=$1 version=$2 commit=$3 folder=$4 system=$5 target there name each code left=()
    client_may "$channel" "$version" "${GITHUB_REF:?}" || return 1
    there=${RUNNER_TEMP:-/tmp}/publish-client-there
    target=porelo-client/$version
    name=$(client_archive "$version" "$system") || return 1
    [ -s "$folder/$name" ] || {
        echo "::error::no $name to publish"
        return 1
    }
    (cd "$folder" && sha256sum "$name" >"$name.sha256") || return 1
    for each in "$name" "$name.sha256"; do
        code=$(client_read "$target/$each" "$there") || return 1
        case $code in
        200)
            cmp -s "$folder/$each" "$there" || {
                echo "::error::$target/$each is published with other bytes, which are never replaced"
                return 1
            }
            ;;
        404) left+=("$each") ;;
        *)
            echo "::error::$target/$each answered HTTP $code"
            return 1
            ;;
        esac
    done
    for each in ${left[@]+"${left[@]}"}; do
        art_put "$folder/$each" "$client_repository/$target/" || return 1
    done
    code=$(client_read "$target/$name" "$there") || return 1
    [ "$code" = 200 ] && [ "$(sha256sum <"$there")" = "$(sha256sum <"$folder/$name")" ] || {
        echo "::error::$target/$name does not answer with the bytes that were uploaded (HTTP $code)"
        return 1
    }
    client_point "$channel" "$version" "$commit" "$folder" "$system"
}

client_read() { # <path below the repository> <file>: read without a token; prints the HTTP status
    art_read "${JF_URL%/}/artifactory/$client_repository/$1" "$2"
}

# A pointer: one JSON object with the version, the archive's path below the repository, its SHA-256 and the commit. It
# never goes back: a build that ends after a newer one leaves it.
client_point() { # <channel> <version> <commit> <folder> <system>
    local channel=$1 version=$2 commit=$3 folder=$4 system=$5 place there code newest name sum
    place=porelo-client/$channel/$system
    there=${RUNNER_TEMP:-/tmp}/publish-client-pointer
    code=$(client_read "$place/latest.json" "$there") || return 1
    case $code in
    200)
        newest=$(jq -er .version "$there") || {
            echo "::error::the pointer at $place names no version"
            return 1
        }
        # '~' sorts before the end, so a version comes after what was built ahead of it.
        [ "$(printf '%s\n' "${newest/-/\~}" "${version/-/\~}" | LC_ALL=C sort -V | tail -n 1)" = "${version/-/\~}" ] || {
            echo "$newest is newer than $version, so the pointer at $place stays"
            return 0
        }
        ;;
    404) ;;
    *)
        echo "::error::the pointer at $place answered HTTP $code"
        return 1
        ;;
    esac
    name=$(client_archive "$version" "$system") || return 1
    sum=$(sha256sum <"$folder/$name") || return 1
    mkdir -p "$folder/$system"
    jq -n --arg version "$version" --arg file "porelo-client/$version/$name" --arg sha256 "${sum%% *}" \
        --arg commit "$commit" '{version: $version, file: $file, sha256: $sha256, commit: $commit}' \
        >"$folder/$system/latest.json" || return 1
    art_put "$folder/$system/latest.json" "$client_repository/$place/"
}
