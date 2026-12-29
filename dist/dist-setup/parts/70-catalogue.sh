# shellcheck shell=sh
# Lets the package manager read this system's package source and Porelo's in a throwaway folder, for a list that
# changes nothing: no source, key or package list of the machine. What is read there is only printed; what is
# installed later comes through the source this script adds, with its key.
read_aside() {
    ASIDE=$(mktemp -d /var/tmp/porelo-setup.XXXXXX)
    trap 'rm -rf "$ASIDE"' 0
    if [ "$FAMILY" = apt ]; then
        mkdir -p "$ASIDE/conf" "$ASIDE/sources" "$ASIDE/lists/partial" "$ASIDE/cache/archives/partial"
        for file in /etc/apt/apt.conf.d/* /etc/apt/apt.conf; do
            [ ! -f "$file" ] || cp "$file" "$ASIDE/conf/"
        done
        for file in /etc/apt/sources.list.d/*; do
            [ ! -f "$file" ] || [ "${file##*/}" = porelo.list ] || cp "$file" "$ASIDE/sources/"
        done
        echo "deb [trusted=yes] $BASE/porelo-dist-deb $DISTRIBUTION main" >"$ASIDE/sources/porelo.list"
        # The main file is read after all parts, so it holds. Programs other packages hang on an update would
        # change the machine.
        cat >"$ASIDE/last.conf" <<ASIDE_LAST
Dir::Etc::sourceparts "$ASIDE/sources";
Dir::State::lists "$ASIDE/lists";
Dir::Cache "$ASIDE/cache";
APT::Sandbox::User "root";
#clear Binary;
#clear APT::Update::Pre-Invoke;
#clear APT::Update::Post-Invoke;
#clear APT::Update::Post-Invoke-Success;
ASIDE_LAST
        note "read for this list alone, so without checking the signature; an install checks it"
        printf 'Dir::Etc::parts "%s";\nDir::Etc::main "%s";\n' "$ASIDE/conf" "$ASIDE/last.conf" >"$ASIDE/apt.conf"
        APT_CONFIG="$ASIDE/apt.conf"
        export APT_CONFIG
    else
        dnf() {
            command dnf --noplugins "--setopt=cachedir=$ASIDE/cache" "--setopt=system_cachedir=$ASIDE/cache" \
                "--setopt=persistdir=$ASIDE/persist" "--setopt=logdir=$ASIDE" \
                "--repofrompath=porelo-aside,$BASE/porelo-dist-rpm/$DISTRIBUTION" \
                --setopt=porelo-aside.gpgcheck=0 "$@"
        }
    fi
}

# Every published agent package declares 'Provides: porelo-agent' - the test stub deliberately not, so it is
# never offered - every transport 'porelo-transport' and every
# homeserver a transport's conversation runs on 'porelo-homeserver', so
# the repository is the catalogue and nobody keeps a list. The same query the daemon's
# 'Installable' method runs - kept word for word, so the two cannot answer differently.
# One row per installable package, as 'name|kind|state|version|description'. One producer, so the
# human table and the JSON cannot disagree about what this machine offers - and so widening a
# column never changes what a program parses.
#
# 'kind' is 'agent', 'transport' or 'homeserver': what a person chooses between. The virtual package name it was
# read from is the mechanism, and the daemon's Installable method answers the same way.
catalogue() {
    if [ "$FAMILY" = apt ]; then
        # apt only warns where a source cannot be reached.
        ls "$ASIDE/lists/"*porelo-dist-deb* >/dev/null 2>&1 || return 1
        for virtual in porelo-agent porelo-transport porelo-homeserver; do
            kind=${virtual#porelo-}
            apt-cache showpkg "$virtual" 2>/dev/null |
                sed -n '/^Reverse Provides:/,$p' | tail -n +2 | awk 'NF {print $1}' | sort -u |
                while read -r name; do
                    [ -n "$name" ] || continue
                    version=$(dpkg-query -W -f='${Version}' "$name" 2>/dev/null || true)
                    if [ -n "$version" ]; then
                        state=installed
                    else
                        state=available
                        version=$(apt-cache show "$name" 2>/dev/null |
                            sed -n 's/^Version: //p' | head -1)
                    fi
                    printf '%s|%s|%s|%s|%s\n' "$name" "$kind" "$state" "$version" \
                        "$(apt-cache show "$name" 2>/dev/null |
                            sed -n 's/^Description: //p' | head -1)"
                done
        done
    else
        for virtual in porelo-agent porelo-transport porelo-homeserver; do
            kind=${virtual#porelo-}
            # Fedora's dnf ends no line by itself, AlmaLinux' adds one more; the newest of each name alone.
            offered="$(dnf -q repoquery --latest-limit=1 --qf '%{name}|%{version}-%{release}|%{summary}\n' \
                --whatprovides "$virtual")" || return 1
            printf '%s\n' "$offered" |
                LC_ALL=C sort -t '|' -k 1,1 -k 2,2Vr | awk -F '|' 'NF && !seen[$1]++' |
                while IFS='|' read -r name version summary; do
                    [ -n "$name" ] || continue
                    state=available
                    rpm -q "$name" >/dev/null 2>&1 && state=installed
                    printf '%s|%s|%s|%s|%s\n' "$name" "$kind" "$state" "$version" "$summary"
                done
        done
    fi
}

# The same rows, as one object. Written from the piped form rather than from the table: a format
# a program parses must not change when a column is widened.
catalogue_json() {
    printf '{"packages":['
    printf '%s\n' "$found" | awk -F'|' '
        function escape(text) {
            gsub(/\\/, "\\\\", text); gsub(/"/, "\\\"", text); return text
        }
        NF >= 5 {
            printf "%s{\"name\":\"%s\",\"kind\":\"%s\",\"description\":\"%s\",",
                (seen++ ? "," : ""), escape($1), escape($2), escape($5)
            printf "\"installed\":%s,\"version\":\"%s\"}",
                ($3 == "installed" ? "true" : "false"), escape($4)
        }'
    printf ']}\n'
}

list_catalogue() {
    found="$(catalogue)" || {
        echo "porelo-setup: Porelo's packages cannot be read, so what there is to install is not known" >&2
        exit 5
    }
    if [ "$JSON" = yes ]; then
        # The object alone on the real stdout; everything else went to stderr from the start, so
        # a caller parses what it reads without stripping anything.
        catalogue_json >&3
        [ -n "$found" ] || echo "nothing yet - no package in this repository declares that" \
            " it provides an agent or a transport." >&2
        exit 0
    fi
    say "what this machine could install"
    printf '   %-34s %-11s %-10s %s\n' PACKAGE KIND STATE DESCRIPTION
    if [ -n "$found" ]; then
        printf '%s\n' "$found" | while IFS='|' read -r name kind state version description; do
            printf '   %-34s %-11s %-10s %s\n' "$name" "$kind" "$state" "$description"
        done
    else
        note "nothing yet - no package in this repository declares that it provides an agent"
        note "or a transport. That line is one per package, and the repositories that build"
        note "them add it; until they do, there is nothing here to choose."
    fi
    cat <<LISTED

   Install one with:  porelo-setup.sh --with <package>
   Installed in every installation, and not listed as a choice: porelo, and the feature 'filter',
   the message filter. Without the filter nothing a task sends is screened, which is what it is
   for - there is no second one to pick. Only '--without filter' leaves it out, after a warning.
LISTED
    exit 0
}
