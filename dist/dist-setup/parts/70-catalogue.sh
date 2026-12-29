# shellcheck shell=sh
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
            dnf repoquery --qf '%{name}|%{version}-%{release}|%{summary}' \
                --whatprovides "$virtual" 2>/dev/null | sort -u |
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
    catalogue | awk -F'|' '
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
    if [ "$JSON" = yes ]; then
        # The object alone on the real stdout; everything else went to stderr from the start, so
        # a caller parses what it reads without stripping anything.
        catalogue_json >&3
        [ -n "$(catalogue)" ] || echo "nothing yet - no package in this repository declares that" \
            " it provides an agent or a transport." >&2
        exit 0
    fi
    say "what this machine could install"
    printf '   %-34s %-11s %-10s %s\n' PACKAGE KIND STATE DESCRIPTION
    found="$(catalogue)"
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
