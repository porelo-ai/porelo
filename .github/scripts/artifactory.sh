# Artifactory's REST interface over curl, for the jobs that publish: nothing is downloaded to speak to it, so
# nothing runs beside the token that a pin or a checksum would have to vouch for.
#
# Sourced, not run. Needs JF_URL (the platform URL, without /artifactory), and JF_ACCESS_TOKEN for art_login.
# The token reaches each curl call as its config on standard input ('-K -'), never in a file and never on a
# command line: neither 'set -x' nor /proc/<pid>/cmdline shows it, and nothing is left on the runner's disk.

. "${BASH_SOURCE[0]%/*}/../actions/porelo-fetch/pinned.sh" || return 1

# Refuses to go on without the token, before any call is made.
art_login() {
    # ':+set' so that a trace shows the word, not the token.
    if [ -z "${JF_ACCESS_TOKEN:+set}" ]; then
        echo "::error::secret JF_ACCESS_TOKEN is not set"
        return 1
    fi
}

# art_curl ARGS...: curl with the token's header on standard input, tried again by the rule of pinned_retry. Tracing is
# off while the token is printed.
art_curl() {
    case $- in *x*) art_trace=1; set +x ;; *) art_trace=0 ;; esac
    # A statement of its own, never a condition: pinned_retry asks for that of a function.
    pinned_retry --attempt "${ART_ATTEMPT:-600}" "Artifactory" art_attempt "$@"
    art_status=$?
    [ "$art_trace" = 0 ] || set -x
    return "$art_status"
}

# One attempt; the header is printed anew each time, since a standard input is spent after the first.
art_attempt() {
    printf 'header = "Authorization: Bearer %s"\n' "$JF_ACCESS_TOKEN" \
        | curl -fsS --proto '=https' --connect-timeout 30 --speed-limit 1024 --speed-time 60 -K - "$@"
}

# art_read URL FILE: the address read as an installer reads it, without a token, into FILE; prints the HTTP status. A 4xx
# is an answer; a 5xx or no answer is tried again.
art_read() {
    pinned_retry --attempt 120 "$1" art_read_attempt "$1" "$2"
}

art_read_attempt() {
    art_code=$(curl -sSL --proto '=https' --proto-redir '=https' --connect-timeout 30 --speed-limit 1024 --speed-time 60 -o "$2" -w '%{http_code}' "$1") || return 1
    case "$art_code" in 5??) echo "::warning::$1 answered HTTP $art_code" >&2; return 1 ;; esac
    echo "$art_code"
}

# art_put FILE TARGET [PROPERTIES]: uploads FILE to TARGET, a path in a repository; a TARGET ending in '/' takes
# the file's own name, as 'jf rt upload --flat=true' did. PROPERTIES are 'key=value' joined by ';', set with the
# upload - a Debian package needs deb.distribution, deb.component and deb.architecture, or it is stored and never
# indexed. Both checksums travel with it, and Artifactory refuses an upload whose bytes do not match them.
art_put() {
    art_file="$1" art_target="$2" art_props="${3:-}"
    [ -f "$art_file" ] || { echo "::error::no file '$art_file' to upload"; return 1; }
    case "$art_target" in */) art_target="$art_target$(basename "$art_file")" ;; esac
    art_curl -o /dev/null -T "$art_file" \
        -H "X-Checksum-Sha1: $(sha1sum "$art_file" | cut -d' ' -f1)" \
        -H "X-Checksum-Sha256: $(sha256sum "$art_file" | cut -d' ' -f1)" \
        "${JF_URL%/}/artifactory/${art_target}${art_props:+;$art_props}"
    echo "  put   $art_target"
}

# art_api METHOD PATH: a call to the REST interface, PATH starting with '/'; prints the answer.
art_api() {
    art_curl -X "$1" "${JF_URL%/}/artifactory$2"
}
