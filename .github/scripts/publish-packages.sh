# shellcheck shell=bash
# The packages of both architectures, from the folders the packaging jobs hand over: held to one version, and waited for
# in the indexes. Sourced, not run; needs dpkg-deb, and JF_URL for publish_indexed.

. "${BASH_SOURCE[0]%/*}/artifactory.sh" || return 1

# publish_both FOLDER...: refuses packages that are not there for both architectures in the same version, before
# anything is uploaded: a person of the other architecture would find an older version or none.
publish_both() {
    local folder file name x86_64='' arm64='' format
    for format in deb rpm; do
        x86_64='' arm64=''
        for folder in "$@"; do
            for file in "$folder"/*."$format"; do
                [ -f "$file" ] || continue
                name=${file##*/}
                case $name in
                *_amd64.deb) x86_64+="${name%_amd64.deb}"$'\n' ;;
                *_arm64.deb) arm64+="${name%_arm64.deb}"$'\n' ;;
                *.x86_64.rpm) x86_64+="${name%.x86_64.rpm}"$'\n' ;;
                *.aarch64.rpm) arm64+="${name%.aarch64.rpm}"$'\n' ;;
                *)
                    echo "::error::$name names neither architecture the packages are published for"
                    return 1
                    ;;
                esac
            done
        done
        x86_64=$(printf '%s' "$x86_64" | sort) arm64=$(printf '%s' "$arm64" | sort)
        if [ -z "$x86_64" ] || [ "$x86_64" != "$arm64" ]; then
            echo "::error::the .$format packages differ between the architectures: x86-64 has" \
                "'${x86_64//$'\n'/ }', arm64 has '${arm64//$'\n'/ }'"
            return 1
        fi
    done
}

# publish_indexed CHANNEL FOLDER...: waits until the indexes an installer of each architecture reads list exactly these
# packages: uploaded is not the same as installable, and an index that lists an older version is not enough.
publish_indexed() {
    local channel=$1 folder file name package architecture failed=0
    shift
    for folder in "$@"; do
        for file in "$folder"/*.deb; do
            [ -f "$file" ] || continue
            name=${file##*/}
            package=$(dpkg-deb -f "$file" Package) || return 1
            architecture=$(dpkg-deb -f "$file" Architecture) || return 1
            publish_await "the Debian index for $architecture" "$name" publish_in_deb \
                "/porelo-dist-deb/dists/$channel/main/binary-$architecture/Packages" \
                "Filename: pool/main/p/$package/$name" || failed=1
        done
        for file in "$folder"/*.rpm; do
            [ -f "$file" ] || continue
            name=${file##*/}
            publish_await "the RPM index" "$name" publish_in_rpm "/porelo-dist-rpm/$channel" "$name" || failed=1
        done
    done
    return "$failed"
}

publish_await() { # <label> <name> <check> <argument>...: asks for two minutes, and no longer where nothing answers
    local label=$1 name=$2 tries=0
    shift 2
    while [ "$tries" -lt 20 ]; do
        if "$@"; then
            echo "  OK    $label lists $name"
            return 0
        elif [ "$?" -eq 2 ]; then
            echo "::error::$label could not be read"
            return 1
        fi
        tries=$((tries + 1))
        sleep 6
    done
    echo "::error::$label never listed $name after two minutes - uploaded but not indexed"
    return 1
}

publish_read() { # <path> <file>: read as an installer reads it, without a token; 1 unless it is there, 2 with no answer
    local code
    code=$(art_read "${JF_URL%/}/artifactory$1" "$2") || return 2
    [ "$code" = 200 ]
}

publish_in_deb() { # <index> <line>
    local index=${RUNNER_TEMP:-/tmp}/publish-packages
    publish_read "$1" "$index" || return
    grep -qxF -- "$2" "$index"
}

# repomd.xml names the primary metadata, which lists the packages by file.
publish_in_rpm() { # <channel's path> <file name>
    local work=${RUNNER_TEMP:-/tmp} primary
    publish_read "$1/repodata/repomd.xml" "$work/publish-repomd" || return
    primary=$(tr -d '\n' <"$work/publish-repomd" | grep -o '<data type="primary">.*' |
        sed 's|</data>.*||' | grep -o '<location href="[^"]*"' | sed 's|.*href="||; s|"$||')
    [ -n "$primary" ] || return 1
    publish_read "$1/$primary" "$work/publish-primary" || return
    case $primary in
    *.gz) gzip -dc "$work/publish-primary" ;;
    *.zst) zstd -dcq "$work/publish-primary" ;;
    *.xz) xz -dc "$work/publish-primary" ;;
    *) cat "$work/publish-primary" ;;
    esac >"$work/publish-primary.xml" || return 1
    grep -qF -- "<location href=\"$2\"" "$work/publish-primary.xml"
}
