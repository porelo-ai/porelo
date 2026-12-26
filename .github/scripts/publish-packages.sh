# shellcheck shell=bash
# What a release or a snapshot puts into the package channels, from the folders the packaging jobs hand over, one for
# each architecture. Sourced, not run; needs dpkg-deb, and JF_URL for all but the first two functions.
#
# A folder holds the .deb and .rpm files of its architecture and its bill of materials, *.cdx.json. The one with the
# x86-64 packages also holds porelo-setup.sh.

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

# publish_versioned CHANNEL FOLDER...: each file whose name carries the version, with its target, one pair a line. The
# setup script is named with the version of the packages it installs, so the two cannot drift apart.
publish_versioned() {
    local channel=$1 folder file package version
    shift
    version=$(publish_version "$@") || return 1
    for folder in "$@"; do
        for file in "$folder"/*.deb; do
            [ -f "$file" ] || continue
            package=$(dpkg-deb -f "$file" Package) || return 1
            [ -n "$package" ] || return 1
            echo "$file porelo-dist-deb/pool/main/p/$package/"
        done
        for file in "$folder"/*.rpm; do
            [ ! -f "$file" ] || echo "$file porelo-dist-rpm/$channel/"
        done
    done
    for folder in "$@"; do
        [ ! -f "$folder/porelo-setup.sh" ] ||
            echo "$folder/porelo-setup.sh porelo-dist-deb/setup/porelo-setup-$version.sh"
    done
}

publish_version() { # <folder>...: the version of porelo's own package
    local folder file version
    for folder in "$@"; do
        for file in "$folder"/porelo_*.deb; do
            [ -f "$file" ] || continue
            version=$(dpkg-deb -f "$file" Version) || return 1
            [ -z "$version" ] || {
                echo "$version"
                return 0
            }
        done
    done
    echo "::error::no version from porelo's package" >&2
    return 1
}

# publish_same PAIRS: succeeds where every file of these pairs, as publish_versioned prints them, is published with the
# same bytes.
publish_same() {
    local file target published=${RUNNER_TEMP:-/tmp}/publish-same
    while read -r file target; do
        case $target in */) target+=${file##*/} ;; esac
        publish_read "/$target" "$published" </dev/null || return 1
        cmp -s "$file" "$published" || return 1
    done <<<"$1"
    rm -f "$published"
}

# publish_upload CHANNEL LEFT FOLDER...: uploads the versioned files the file LEFT names, one a line, and the files that
# move with each release. Those go before the last versioned one: a rerun finds a versioned file missing until they
# are up, so an upload that breaks off never leaves them old behind a whole release. An empty LEFT is a release that is
# whole, so nothing is uploaded.
publish_upload() {
    local channel=$1 list=$2 file target last line targets left=()
    shift 2
    targets=$(publish_versioned "$channel" "$@") || return 1
    [ -f "$list" ] || {
        echo "::error::'$list', which names the files to upload, is not there"
        return 1
    }
    while IFS= read -r line; do
        [ -z "$line" ] || left+=("$line")
    done <"$list"
    [ "${#left[@]}" -gt 0 ] || {
        echo "every file is published already"
        return 0
    }
    last=$((${#left[@]} - 1))
    # Every name first, so an unknown one ends this before the first upload.
    for file in "${left[@]}"; do
        publish_target "$file" "$targets" >/dev/null || return 1
    done
    for file in "${left[@]:0:last}"; do
        target=$(publish_target "$file" "$targets") || return 1
        publish_put "$channel" "$file" "$target" || return 1
    done
    publish_moving "$channel" "$@" || return 1
    target=$(publish_target "${left[last]}" "$targets") || return 1
    publish_put "$channel" "${left[last]}" "$target"
}

publish_target() { # <file> <pairs>: the target the pairs give the file
    local file target
    while read -r file target; do
        [ "$file" != "$1" ] || {
            echo "$target"
            return 0
        }
    done <<<"$2"
    echo "::error::'$1' is no file of this release" >&2
    return 1
}

publish_put() { # <channel> <file> <target>: a .deb with what the index files it under, its own architecture among it
    local architecture=''
    case $2 in
    *.deb)
        architecture=$(dpkg-deb -f "$2" Architecture) || return 1
        [ -n "$architecture" ] || return 1
        art_put "$2" "$3" "deb.distribution=$1;deb.component=main;deb.architecture=$architecture"
        ;;
    *) art_put "$2" "$3" ;;
    esac
}

# The bills, which can be read beside the packages without installing one, and the setup script under the name a caller
# with no version yet asks for: a release's alone once there is one, so the address a person is given installs a
# release. None of them goes back: where the channel lists a newer version, they stay that one's.
publish_moving() { # <channel> <folder>...
    local channel=$1 folder file code version newer=0
    shift
    version=$(publish_version "$@") || return 1
    publish_newer "$channel" "$version" || newer=$?
    case $newer in
    0)
        echo "a newer version than $version is published: the bills and the latest setup script stay as they are"
        return 0
        ;;
    2)
        echo "::error::the index of the $channel channel could not be read"
        return 1
        ;;
    esac
    code=$(art_read "${JF_URL%/}/artifactory/porelo-dist-deb/dists/releases/Release" /dev/null) || return 1
    case $code in
    200 | 404) ;;
    *)
        echo "::error::the release channel answered HTTP $code"
        return 1
        ;;
    esac
    for folder in "$@"; do
        for file in "$folder"/*.cdx.json; do
            [ -f "$file" ] || continue
            art_put "$file" porelo-dist-deb/pool/main/p/porelo/ || return 1
            art_put "$file" "porelo-dist-rpm/$channel/" || return 1
        done
        if [ -f "$folder/porelo-setup.sh" ] && { [ "$channel" = releases ] || [ "$code" = 404 ]; }; then
            art_put "$folder/porelo-setup.sh" porelo-dist-deb/setup/porelo-setup-latest.sh || return 1
        fi
    done
}

# Whether the channel lists a newer version of porelo's package: 1 where it does not, 2 with no answer.
publish_newer() { # <channel> <version>
    local index=${RUNNER_TEMP:-/tmp}/publish-newer newest
    # No index yet is a channel without a version.
    publish_read "/porelo-dist-deb/dists/$1/main/binary-amd64/Packages" "$index" || return
    # 'sort -V' puts a '~' before the end of a name, as Debian orders versions.
    newest=$({
        echo "$2"
        awk '$1 == "Package:" { name = $2 } $1 == "Version:" && name == "porelo" { print $2 }' "$index"
    } | LC_ALL=C sort -V | tail -n 1)
    [ "$newest" != "$2" ]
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

# repomd.xml names the primary metadata, which lists the packages by file, and its checksum: dnf refuses any other
# bytes.
publish_in_rpm() { # <channel's path> <file name>
    local work=${RUNNER_TEMP:-/tmp} data primary checksum tool
    publish_read "$1/repodata/repomd.xml" "$work/publish-repomd" || return
    data=$(tr -d '\n' <"$work/publish-repomd" | grep -o '<data type="primary">.*' | sed 's|</data>.*||')
    primary=$(sed -n 's|.*<location href="\([^"]*\)".*|\1|p' <<<"$data")
    checksum=$(sed -n 's|.*<checksum type="\([a-z0-9]*\)"[^>]*>\([0-9a-f]*\)</checksum>.*|\1 \2|p' <<<"$data")
    [ -n "$primary" ] || return 1
    case $checksum in
    'sha '* | 'sha1 '*) tool=sha1sum ;;
    'sha256 '*) tool=sha256sum ;;
    'sha512 '*) tool=sha512sum ;;
    *)
        echo "::warning::repomd.xml names no checksum of $primary that is known here"
        return 1
        ;;
    esac
    publish_read "$1/$primary" "$work/publish-primary" || return
    [ "$("$tool" <"$work/publish-primary")" = "${checksum#* }  -" ] || {
        echo "::warning::$primary has another checksum than repomd.xml names"
        return 1
    }
    case $primary in
    *.gz) gzip -dc "$work/publish-primary" ;;
    *.zst) zstd -dcq "$work/publish-primary" ;;
    *.xz) xz -dc "$work/publish-primary" ;;
    *) cat "$work/publish-primary" ;;
    esac >"$work/publish-primary.xml" || return 1
    grep -qF -- "<location href=\"$2\"" "$work/publish-primary.xml"
}
