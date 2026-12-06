# shellcheck shell=bash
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

# art_curl ARGS...: curl with the token's header on standard input, tried again by the rule of pinned_retry, each
# attempt ended after ART_ATTEMPT seconds (600). A 2xx prints the answer. A 5xx, a 429 or no answer is tried again,
# and a Retry-After the server sent is waited out first, as far as the 900 s deadline leaves. Any other status, a 4xx
# refusal or a redirect, is final: it is not tried again, and Artifactory's status and answer go to standard error.
# Tracing is off while the token is printed.
art_curl() {
    art_dir=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/art.XXXXXX") || return 1
    art_start=$(pinned_now) || { rm -rf "$art_dir"; return 1; }
    case $- in *x*) art_trace=1; set +x ;; *) art_trace=0 ;; esac
    # A statement of its own, never a condition: pinned_retry asks for that of a function.
    pinned_retry --attempt "${ART_ATTEMPT:-600}" "Artifactory" art_attempt "$@"
    art_status=$?
    if [ "$art_status" -eq 0 ]; then
        art_code=$(cat "$art_dir/code")
        case "$art_code" in
            2??) cat "$art_dir/body" ;;
            *)
                echo "::error::Artifactory answered HTTP $art_code: $(art_said "$art_dir/body")" >&2
                art_status=1
                ;;
        esac
    fi
    rm -rf "$art_dir"
    [ "$art_trace" = 0 ] || set -x
    return "$art_status"
}

# One attempt; the header is printed anew each time, since a standard input is spent after the first. Succeeds for
# every answer that is final, with its status in $art_dir/code and its body in $art_dir/body.
art_attempt() {
    local code
    rm -f "$art_dir/code"
    code=$(printf 'header = "Authorization: Bearer %s"\n' "$JF_ACCESS_TOKEN" \
        | curl -sS --proto '=https' --connect-timeout 30 --max-time "${ART_ATTEMPT:-600}" \
            --speed-limit 1024 --speed-time 60 -D "$art_dir/headers" -o "$art_dir/body" -w '%{http_code}' \
            -K - "$@") || return 1
    echo "$code" >"$art_dir/code"
    case "$code" in
        429 | 5??)
            echo "::warning::Artifactory answered HTTP $code: $(art_said "$art_dir/body")" >&2
            art_wait "$art_dir/headers"
            return 1
            ;;
    esac
}

# art_said FILE: the start of an answer on one line, so no line of it is read as a workflow command.
art_said() {
    head -c 2000 "$1" | tr '\r\n' '  '
}

# art_wait HEADERS: waits out the Retry-After in a file of response headers, when it names whole seconds: at most
# 5 min, and never past the 900 s from art_start that pinned_retry gives all attempts.
art_wait() {
    local after left
    after=$(sed -n 's/^[Rr][Ee][Tt][Rr][Yy]-[Aa][Ff][Tt][Ee][Rr]:[[:space:]]*\([0-9][0-9]*\)[[:space:]]*$/\1/p' "$1" | tail -n 1)
    [ -n "$after" ] || return 0
    left=$((900 - ($(pinned_now) - art_start)))
    [ "$after" -le 300 ] || after=300
    [ "$after" -le "$left" ] || after=$left
    [ "$after" -le 0 ] || sleep "$after"
}

# art_read URL FILE: the address read as an installer reads it, without a token, into FILE; prints the HTTP status. A 4xx
# is an answer; a 5xx, a 429 or no answer is tried again, after a Retry-After the server sent.
art_read() {
    art_start=$(pinned_now) || return 1
    pinned_retry --attempt 120 "$1" art_read_attempt "$1" "$2"
}

art_read_attempt() {
    local headers
    headers=$(mktemp "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/art.XXXXXX") || return 1
    art_code=$(curl -sSL --proto '=https' --proto-redir '=https' --connect-timeout 30 --speed-limit 1024 --speed-time 60 -D "$headers" -o "$2" -w '%{http_code}' "$1") || { rm -f "$headers"; return 1; }
    case "$art_code" in
        429 | 5??)
            echo "::warning::$1 answered HTTP $art_code" >&2
            art_wait "$headers"
            rm -f "$headers"
            return 1
            ;;
    esac
    rm -f "$headers"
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
    art_sha1=$(sha1sum "$art_file" | cut -d' ' -f1)
    art_sha256=$(sha256sum "$art_file" | cut -d' ' -f1)
    if [ -z "$art_sha1" ] || [ -z "$art_sha256" ]; then
        echo "::error::no checksums of '$art_file' to upload it with"
        return 1
    fi
    art_curl -T "$art_file" \
        -H "X-Checksum-Sha1: $art_sha1" \
        -H "X-Checksum-Sha256: $art_sha256" \
        "${JF_URL%/}/artifactory/${art_target}${art_props:+;$art_props}" >/dev/null || return 1
    echo "  put   $art_target"
}

# art_api METHOD PATH: a call to the REST interface, PATH starting with '/'; prints the answer.
art_api() {
    art_curl -X "$1" "${JF_URL%/}/artifactory$2"
}
