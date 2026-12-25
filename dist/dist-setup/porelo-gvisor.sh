#!/bin/sh
#
# Installs the pinned gVisor runtime: https://gvisor.dev/.
# Run as root; status is readable by every account and changes nothing.
#
# Usage: porelo-gvisor.sh install|remove|status [options]
#
#   --json  One JSON object on stdout; everything for a person goes to stderr
#   --show  Print every command and run none (install and remove only)
#   --help  This text
#
# Exit codes: 0 done or already so, 2 wrong arguments, 3 unsupported system or processor,
# 4 not root, 5 a step failed, 69 state or lock unreadable, 75 feature held.
set -eu
umask 022
PATH=/usr/sbin:/usr/bin:/sbin:/bin
export PATH
LC_ALL=C
export LC_ALL
# Neither the shell nor the archive tools read options from the caller's environment.
unset CDPATH ENV BASH_ENV TAR_OPTIONS ZSTD_CLEVEL ZSTD_NBTHREADS

RELEASE=20261224.0
OLDEST=20261224.0
ARCHIVE_URL=https://storage.googleapis.com/gvisor/releases/release/20261224.0/x86_64/gvisor.tar.zstd
ARCHIVE_SHA256=f7f354bede8a4db7d4558992f35f2d3de06d5db1b93ec2bc49ccca187b7178d8
ARCHIVE_BYTES=65937443
MIRROR=https://fuinorg.jfrog.io/artifactory/porelo-files

ROOT=
OWNER=0
GROUP=0
PRIVILEGED=no
JSON=no
SHOW=no
ACTION=
TEST_DIR=
STATE=unread
ACTIVE=
MISSING=
MSG='the state could not be read'
CHANGED=false
STAGE=
CONFIG_TMP=
NEW_RELEASE=no
BASE_CREATED=no
CONFIG_CHANGED=no
HAD_CONFIG=no
HAD_LOCK=no
HAD_RECORDS=no
HAD_FEATURES=no
TAKEN=no
COMMITTED=no
LOCK_SECONDS=300

# Reserve stdout before parsing, including errors in a call that asks for JSON.
for argument in "$@"; do
    [ "$argument" != --json ] || JSON=yes
done
if [ "$JSON" = yes ]; then
    exec 3>&1 1>&2
else
    exec 3>&1
fi
say() { printf '\n== %s ==\n' "$1"; }
note() { printf '   %s\n' "$1"; }
fail() {
    MSG=$2
    printf 'porelo-gvisor: %s\n' "$MSG" >&2
    exit "$1"
}
run() {
    printf '   $ %s\n' "$*"
    [ "$SHOW" = yes ] && return 0
    "$@"
}
answer() {
    [ "$JSON" = yes ] || return 0
    if [ "$ACTION" = status ]; then
        printf '{"v":1,"state":"%s"' "$STATE" >&3
        [ -z "$ACTIVE" ] || printf ',"release":"%s"' "$ACTIVE" >&3
        printf ',"named":"%s","oldest":"%s"' "$RELEASE" "$OLDEST" >&3
        case $STATE in
        partial) printf ',"missing":[%s]' "$MISSING" >&3 ;;
        unread) printf ',"msg":"%s"' "$MSG" >&3 ;;
        esac
        printf '}\n' >&3
    else
        printf '{"v":1,"changed":%s,"release":' "$CHANGED" >&3
        if [ -n "$ACTIVE" ]; then printf '"%s"' "$ACTIVE" >&3; else printf null >&3; fi
        printf '}\n' >&3
    fi
}
removal_remaining() {
    echo 'porelo-gvisor: removal committed; remains:' >&2
    for remaining in "$CONFIG" "$RECORDS" "$LOCK" "$ROOT/usr/lib"/.porelo-gvisor-remove.*; do
        [ -e "$remaining" ] || [ -L "$remaining" ] || continue
        printf '   %s\n' "$remaining" >&2
    done
    if [ -d "$FEATURES" ] && [ -z "$(find "$FEATURES" -mindepth 1 -maxdepth 1 -print -quit)" ]; then
        printf '   %s (empty shared directory)\n' "$FEATURES" >&2
    fi
}
cleanup() {
    result=$?
    trap '' HUP INT TERM
    trap - 0
    # Roll back only paths this run changed. The previous current link is untouched until commit.
    if [ "$COMMITTED" = no ] && [ -n "$STAGE" ]; then
        rollback=0
        if [ "$ACTION" = install ]; then
            if [ "$NEW_RELEASE" = yes ]; then rm -rf -- "${BASE:?}/${RELEASE:?}" || rollback=1; fi
            if [ -e "$STAGE/previous-release" ]; then mv -T -- "$STAGE/previous-release" "$BASE/$RELEASE" || rollback=1; fi
            if [ "$CONFIG_CHANGED" = yes ]; then
                if [ "$HAD_CONFIG" = yes ]; then
                    mv -Tf -- "$STAGE/previous-config" "$CONFIG" || rollback=1
                else
                    rm -f -- "$CONFIG" || rollback=1
                fi
            fi
            [ "$HAD_LOCK" = yes ] || rm -f -- "$LOCK" || rollback=1
            [ "$HAD_RECORDS" = yes ] || rm -rf -- "$RECORDS" || rollback=1
            if [ "$HAD_FEATURES" = no ] && [ -d "$FEATURES" ]; then
                rmdir -- "$FEATURES" || rollback=1
            fi
            if [ "$BASE_CREATED" = yes ] && [ -d "$BASE" ]; then rmdir -- "$BASE" || rollback=1; fi
        else
            if [ -e "$STAGE/removed-base" ]; then mv --no-copy -T -- "$STAGE/removed-base" "$BASE" || rollback=1; fi
        fi
        if [ "$rollback" != 0 ]; then
            printf 'porelo-gvisor: rollback failed; recovery files remain in %s\n' "$STAGE" >&2
            STAGE=
            result=5
        fi
    fi
    if [ "$TAKEN" = yes ] && [ "$result" != 0 ]; then
        if ! run porelo feature give-back gvisor; then
            echo 'porelo-gvisor: the feature lock could not be given back' >&2
            result=69
        fi
    fi
    if [ -n "$CONFIG_TMP" ]; then rm -f -- "$CONFIG_TMP" || result=5; fi
    if [ "$ACTION" = remove ] && [ "$COMMITTED" = yes ] && [ "$result" != 0 ]; then
        removal_remaining
    fi
    if [ -n "$STAGE" ] && { [ "$ACTION" != remove ] || [ "$COMMITTED" != yes ]; }; then
        rm -rf -- "$STAGE" || {
            echo 'porelo-gvisor: temporary files could not be removed' >&2
            result=5
        }
    fi
    answer
    exit "$result"
}
trap cleanup 0
trap 'exit 5' HUP INT TERM

while [ $# -gt 0 ]; do
    case $1 in
    install | remove | status)
        [ -z "$ACTION" ] || fail 2 'give exactly one of install, remove or status'
        ACTION=$1
        shift
        ;;
    --json) shift ;;
    --show)
        SHOW=yes
        shift
        ;;
    --test-dir)
        [ $# -ge 2 ] || fail 2 '--test-dir needs a directory'
        [ -z "$TEST_DIR" ] || fail 2 '--test-dir may be given only once'
        TEST_DIR=$2
        shift 2
        ;;
    --help)
        sed -n '2,/^set -eu/p' "$0" | sed '$d; s/^# \{0,1\}//'
        exit 0
        ;;
    *) fail 2 'unexpected argument; use --help' ;;
    esac
done
[ -n "$ACTION" ] || fail 2 'give install, remove or status'
[ "$ACTION:$SHOW" != status:yes ] || fail 2 '--show is for install and remove'

# One test seam, never enabled by an environment variable or a PATH-supplied id. Every kernel uid
# must be nonzero before any test path or pin is read. It grants no privilege:
# a test can write only what its ordinary account can already write. Root rejects it outright.
UID_NOW=
UID_REAL=
UID_SAVED=
UID_FILES=
IDENTITY_GROUP=
# Reading the kernel's own identity with shell builtins also lets --show avoid running probes.
# No identity is needed for an ordinary --show, which uses only the fixed paths and pin.
if [ "$SHOW" != yes ] || [ -n "$TEST_DIR" ]; then
    while read -r field real effective saved filesystem rest; do
        case $field in
        Uid:)
            UID_REAL=$real
            UID_NOW=$effective
            UID_SAVED=$saved
            UID_FILES=$filesystem
            ;;
        Gid:) IDENTITY_GROUP=$effective ;;
        esac
    done </proc/self/status || fail 69 'cannot read the kernel process identity'
    [ -n "$UID_NOW" ] && [ -n "$IDENTITY_GROUP" ] || fail 69 'cannot read the kernel process identity'
fi
[ "$UID_NOW" != 0 ] || PRIVILEGED=yes
if [ -n "$TEST_DIR" ]; then
    if [ "$UID_NOW" = 0 ] || [ "$UID_REAL" = 0 ] || [ "$UID_SAVED" = 0 ] || [ "$UID_FILES" = 0 ]; then
        fail 2 'root cannot use --test-dir'
    fi
    case $TEST_DIR in /*) ;; *) fail 2 'the test directory must be absolute' ;; esac
    case $TEST_DIR in *[!A-Za-z0-9/._-]* | */../* | */.. | */./*) fail 2 'invalid test directory' ;; esac
    ROOT=$TEST_DIR/root
    OWNER=$UID_NOW
    GROUP=$IDENTITY_GROUP
    IFS='|' read -r RELEASE OLDEST ARCHIVE_SHA256 ARCHIVE_BYTES ARCHIVE_URL MIRROR <"$TEST_DIR/pin" || fail 2 'cannot read the test pin'
    PATH=$TEST_DIR/bin:$PATH
    export PATH
    PRIVILEGED=yes
    if [ -f "$TEST_DIR/privileged" ]; then read -r PRIVILEGED <"$TEST_DIR/privileged"; fi
fi
valid_release() {
    case $1 in
    20[0-9][0-9][0-9][0-9][0-9][0-9].[0-9]*)
        revision=${1#*.}
        case $revision in *[!0-9]*) return 1 ;; esac
        [ "${#revision}" -le 6 ]
        ;;
    *) return 1 ;;
    esac
}
if ! valid_release "$RELEASE" || ! valid_release "$OLDEST"; then fail 2 'invalid release pin'; fi
[ "${#ARCHIVE_SHA256}" -eq 64 ] || fail 2 'invalid digest pin'
case $ARCHIVE_SHA256 in *[!0-9a-f]*) fail 2 'invalid digest pin' ;; esac
case $ARCHIVE_BYTES in '' | *[!0-9]*) fail 2 'invalid archive size' ;; esac
for address in "$ARCHIVE_URL" "$MIRROR"; do
    case $address in https://*) ;; *) fail 2 'the pin needs HTTPS addresses' ;; esac
    case $address in *[!A-Za-z0-9:/._+-]*) fail 2 'invalid pin address' ;; esac
done
BASE=$ROOT/usr/lib/porelo-gvisor
CONFIG=$ROOT/etc/tmpfiles.d/porelo-feature-gvisor.conf
FEATURES=$ROOT/run/porelo-features
LOCK=$FEATURES/gvisor.lock
RECORDS=$FEATURES/gvisor.d
CONFIG_BODY='d /run/porelo-features 0755 root root -
f /run/porelo-features/gvisor.lock 0644 root root -
d /run/porelo-features/gvisor.d 1777 root root -'

# Each existing component, including an ancestor, must be an ordinary root-owned directory or
# file with no group/other write. current is the sole deliberate link, checked separately below.
safe_path() {
    check=$1
    while [ "$check" != "$ROOT" ] && [ -n "$check" ]; do
        [ ! -L "$check" ] || return 1
        if [ -e "$check" ]; then
            [ -d "$check" ] || [ -f "$check" ] || return 1
            [ "$check" = "$1" ] || [ -d "$check" ] || return 1
            metadata=$(stat -c '%u %a' -- "$check") || return 1
            read -r uid mode <<META
$metadata
META
            [ "$uid" = "$OWNER" ] && [ $((0$mode & 022)) -eq 0 ] && [ -r "$check" ] || return 1
            if [ -d "$check" ]; then [ -x "$check" ] || return 1; fi
        fi
        [ "$check" != / ] || break
        check=${check%/*}
        [ -n "$check" ] || check=/
    done
}
safe_tree() {
    safe_path "$1" || return 1
    [ -d "$1" ] || return 0
    bad=$(find "$1" \( ! -uid "$OWNER" -o -perm /022 -o -type l \
        -o \( ! -type d ! -type f \) \) -print -quit) || return 1
    [ -z "$bad" ] || return 1
    bad=$(find "$1" \( ! -readable -o \( -type d ! -executable \) \) -print -quit) || return 1
    [ -z "$bad" ]
}
whole_release() {
    [ -d "$1" ] && [ -f "$1/runsc" ] && [ -x "$1/runsc" ] &&
        [ -f "$1/containerd-shim-runsc-v1" ] && [ -x "$1/containerd-shim-runsc-v1" ] &&
        [ -d "$1/gvisor-bin" ] && [ -n "$(find "$1/gvisor-bin" -type f -print -quit)" ]
}
missing() { MISSING="${MISSING}${MISSING:+,}\"$1\""; }
read_state() {
    STATE=unread
    ACTIVE=
    MISSING=
    safe_path "$ROOT/usr/lib" && safe_path "$BASE" && safe_path "$CONFIG" && safe_path "$LOCK" || return 1
    if [ -e "$CONFIG" ] && [ ! -f "$CONFIG" ]; then return 1; fi
    if [ -e "$LOCK" ] && [ ! -f "$LOCK" ]; then return 1; fi
    if [ -e "$RECORDS" ] || [ -L "$RECORDS" ]; then
        [ ! -L "$RECORDS" ] && [ -d "$RECORDS" ] && [ -r "$RECORDS" ] && [ -x "$RECORDS" ] || return 1
        [ "$(stat -c '%u %a' -- "$RECORDS")" = "$OWNER 1777" ] || return 1
    fi
    if [ -e "$BASE" ] && [ ! -d "$BASE" ]; then return 1; fi
    if [ ! -e "$BASE" ] && [ ! -L "$BASE/current" ] && [ ! -e "$CONFIG" ] && [ ! -e "$LOCK" ] && [ ! -e "$RECORDS" ]; then
        STATE=absent
        return 0
    fi
    # Check every release, not just the one selected, before root could move or remove any of it.
    for entry in "$BASE"/* "$BASE"/.[!.]* "$BASE"/..?*; do
        [ "$entry" != "$BASE/current" ] || continue
        [ -e "$entry" ] || [ -L "$entry" ] || continue
        safe_tree "$entry" || return 1
    done
    if [ -L "$BASE/current" ]; then
        target=$(readlink -- "$BASE/current") || return 1
        valid_release "$target" || return 1
        [ "$(stat -c '%u' -- "$BASE/current")" = "$OWNER" ] || return 1
        ACTIVE=$target
        safe_tree "$BASE/$ACTIVE" || return 1
        for binary in runsc containerd-shim-runsc-v1; do
            [ -f "$BASE/$ACTIVE/$binary" ] && [ -x "$BASE/$ACTIVE/$binary" ] || missing "$binary"
        done
        [ -d "$BASE/$ACTIVE/gvisor-bin" ] && [ -n "$(find "$BASE/$ACTIVE/gvisor-bin" -type f -print -quit)" ] || missing 'gvisor-bin helpers'
        first=$(printf '%s\n%s\n' "$OLDEST" "$ACTIVE" | sort -V | head -1)
        [ "$first" = "$OLDEST" ] || missing "gVisor $RELEASE"
    elif [ -e "$BASE/current" ]; then
        return 1
    else
        missing 'current release link'
    fi
    [ -f "$CONFIG" ] && [ "$(cat "$CONFIG")" = "$CONFIG_BODY" ] || missing 'feature lock configuration'
    [ -f "$LOCK" ] || missing 'feature lock'
    [ -d "$RECORDS" ] || missing 'feature records directory'
    if [ -z "$MISSING" ]; then STATE=installed; else STATE=partial; fi
}

# --show executes no probe or mutation of the machine. Where a probe decides a branch it shows
# that probe and both branches, with private temporary paths represented by <temporary directory>.
show_commands() {
    if [ "$ACTION" = install ]; then
        say "installing gVisor $RELEASE"
        note 'probes decide which of these commands a real run needs'
        run uname -sm
        run stat -c '%u %a' /usr /usr/lib /etc/tmpfiles.d /run
        run df -Pk /usr
        run flock -x -w 300 9
        run mktemp -d /usr/lib/.porelo-gvisor.XXXXXXXXXX
        run curl --disable --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --proxy '' --noproxy '*' --connect-timeout 30 --max-time 600 --speed-limit 1024 --speed-time 60 -o '<temporary directory>/archive' "$ARCHIVE_URL"
        run curl --disable --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --proxy '' --noproxy '*' --connect-timeout 30 --max-time 600 --speed-limit 1024 --speed-time 60 -o '<temporary directory>/archive' "$MIRROR/pinned/$ARCHIVE_SHA256/${ARCHIVE_URL##*/}"
        run sha256sum '<temporary directory>/archive'
        run stat -c %s '<temporary directory>/archive'
        run command -v zstd
        run apt-get -o DPkg::Lock::Timeout=300 update -qq
        note 'retry only a held lists lock, with sleep at most 5 s and one 300-second deadline from /proc/uptime'
        run sleep '<at most 5 seconds of the remaining budget>'
        run apt-get -o DPkg::Lock::Timeout=300 install -y -qq zstd
        run dnf install -y -q zstd
        run mkdir '<temporary directory>/release'
        run tar --zstd --extract --file '<temporary directory>/archive' --directory '<temporary directory>/release' --no-same-owner --no-same-permissions
        run find '<temporary directory>/release' -type l -print
        run chmod -R go-w '<temporary directory>/release'
        run chown -R "$OWNER:$GROUP" '<temporary directory>/release'
        run install -d -m 0755 "$BASE"
        run mv '<temporary directory>/release' "$BASE/$RELEASE"
        run cp -p "$CONFIG" '<temporary directory>/previous-config'
        run mktemp "$ROOT/etc/tmpfiles.d/.porelo-gvisor.XXXXXXXXXX"
        note "write the feature lock lines to the private file: $CONFIG_BODY"
        run chmod 0644 '<private configuration file>'
        run mv -Tf '<private configuration file>' "$CONFIG"
        run systemd-tmpfiles --create "$CONFIG"
        run ln -s "$RELEASE" '<temporary directory>/current'
        run mv -Tf '<temporary directory>/current' "$BASE/current"
        run readlink -v /proc/'<pid>'/exe
        run readlink -v /proc/'<pid>'/task/'<tid>'/exe
        run rm -rf '<unused older release>' '<temporary directory>'
        note 'rollback restores replaced files and removes only what this run created on failure'
        ACTIVE=$RELEASE
    else
        say 'removing gVisor'
        run flock -x -w 300 9
        run test -f "$LOCK"
        run porelo feature take gvisor --until-pid "$$"
        run readlink -v /proc/'<pid>'/exe
        run readlink -v /proc/'<pid>'/task/'<tid>'/exe
        run mktemp -d /usr/lib/.porelo-gvisor-remove.XXXXXXXXXX
        run stat -c %d "$BASE" '<temporary directory>'
        run mv --no-copy -T -- "$BASE" '<temporary directory>/removed-base'
        note 'the same-filesystem folder rename commits removal; changed is true from here'
        run rm -f -- "$CONFIG"
        run rm -rf -- "$RECORDS"
        run rm -f -- "$LOCK"
        run rmdir "$FEATURES"
        run rm -rf -- '<pending removal directories>'
        note 'on failure, report what remains for a later remove and run:'
        run porelo feature give-back gvisor
    fi
    note 'no command ran'
}
if [ "$SHOW" = yes ]; then
    show_commands
    exit 0
fi
if [ "$ACTION" != status ]; then
    [ "$PRIVILEGED" = yes ] || fail 4 'this has to run as root - it installs or removes the runtime'
fi
read_state || fail 69 'the installation has an unreadable, linked or unsafe path'
if [ "$ACTION" = status ]; then
    note "gVisor: $STATE${ACTIVE:+ ($ACTIVE)}, named $RELEASE, oldest $OLDEST"
    exit 0
fi
# Both mutating actions serialize on the same existing directory inode, leaving no extra lock
# file and needing no program of Porelo for install. Re-read only once the lock is held.
exec 9<"$ROOT/usr/lib"
run flock -x -w 300 9 || fail 75 'another runtime installation or removal holds the installation lock'
read_state || fail 69 'the installation has an unreadable, linked or unsafe path'

process_executable() {
    executable=
    if exe_answer=$(readlink -v -- "$1" 2>&1); then
        executable=$exe_answer
        return 0
    fi
    # LC_ALL=C makes ENOENT distinguishable from EACCES and other failures. A zombie or a
    # kernel thread has no executable even while its /proc directory and exe link stand.
    case $exe_answer in
    *': No such file or directory') return 0 ;;
    *) fail 69 'cannot read a process executable; the installation was kept' ;;
    esac
}
processes_from() {
    busy=no
    [ -r "$ROOT/proc" ] && [ -x "$ROOT/proc" ] || fail 69 'cannot check processes using gVisor'
    for process in "$ROOT"/proc/[0-9]*; do
        [ -d "$process" ] || continue
        [ -r "$process" ] && [ -x "$process" ] || fail 69 'cannot check a process using gVisor'
        process_executable "$process/exe"
        case $executable in "$1"/*) busy=yes ;; esac
        [ -z "$executable" ] || continue
        # A terminated leader may leave live threads whose executable is still in use.
        if [ -d "$process/task" ]; then
            [ -r "$process/task" ] && [ -x "$process/task" ] || fail 69 'cannot read the threads of a process'
            for thread in "$process"/task/[0-9]*; do
                [ -d "$thread" ] || continue
                [ -r "$thread" ] && [ -x "$thread" ] || fail 69 'cannot read a process thread'
                process_executable "$thread/exe"
                case $executable in "$1"/*) busy=yes ;; esac
            done
        fi
    done
}

has_zstd() {
    # The explicit non-root fixture supplies the installed-command inventory in its bin folder.
    if [ -n "$TEST_DIR" ]; then [ -x "$TEST_DIR/bin/zstd" ]; else command -v zstd >/dev/null 2>&1; fi
}
uptime_seconds() {
    read -r up rest <"$ROOT/proc/uptime" || return 1
    seconds=${up%%.*}
    case $seconds in '' | *[!0-9]*) return 1 ;; esac
    printf '%s\n' "$seconds"
}
apt_update() {
    start=$(uptime_seconds) || fail 5 'cannot read the monotonic clock for the package lists lock'
    deadline=$((start + LOCK_SECONDS))
    while :; do
        now=$(uptime_seconds) || fail 5 'cannot read the monotonic clock for the package lists lock'
        [ "$now" -lt "$deadline" ] || fail 5 'the package lists lock exceeded its 300-second deadline'
        if run apt-get -o "DPkg::Lock::Timeout=$LOCK_SECONDS" update -qq >"$STAGE/apt-update" 2>&1; then
            cat "$STAGE/apt-update"
            return 0
        fi
        cat "$STAGE/apt-update"
        # Only contention can improve by waiting: permission, repository and network errors stop.
        if ! grep -Fq 'Could not get lock /var/lib/apt/lists/lock' "$STAGE/apt-update" ||
            ! grep -Eq 'It is held by process|Resource temporarily unavailable' "$STAGE/apt-update"; then
            fail 5 'the package list could not be refreshed'
        fi
        now=$(uptime_seconds) || fail 5 'cannot read the monotonic clock for the package lists lock'
        left=$((deadline - now))
        [ "$left" -gt 0 ] || fail 5 'the package lists lock exceeded its 300-second deadline'
        pause=5
        [ "$left" -ge "$pause" ] || pause=$left
        run sleep "$pause" || fail 5 'the wait for the package lists lock failed'
    done
}

pending_removals() {
    pending=no
    for retired in "$ROOT/usr/lib"/.porelo-gvisor-remove.*; do
        [ -e "$retired" ] || [ -L "$retired" ] || continue
        safe_path "$retired" && [ -d "$retired" ] &&
            [ "$(stat -c '%u %a' -- "$retired")" = "$OWNER 700" ] || fail 69 'a pending removal directory is unsafe'
        pending=yes
    done
}

collect_old() {
    for old in "$BASE"/*; do
        [ -d "$old" ] && [ ! -L "$old" ] || continue
        name=${old##*/}
        valid_release "$name" || continue
        [ "$name" != "$RELEASE" ] || continue
        processes_from "$old"
        if [ "$busy" = yes ]; then
            note "$name stays while a process runs from it"
        else
            # A start that read the old link and executes after this scan fails cleanly in microseconds.
            run rm -rf -- "$old" || fail 5 'an unused older release could not be removed'
            CHANGED=true
        fi
    done
}

if [ "$ACTION" = install ]; then
    if [ "$STATE" = installed ] && [ "$ACTIVE" = "$RELEASE" ]; then
        collect_old
        note "gVisor $RELEASE already there; changed: $CHANGED"
        exit 0
    fi
    reuse=no
    if whole_release "$BASE/$RELEASE"; then
        reuse=yes
    elif [ "$ACTIVE" = "$RELEASE" ]; then
        processes_from "$BASE/$RELEASE"
        [ "$busy" = no ] || fail 75 'the incomplete active release is in use; nothing was changed'
    fi
    case $(uname -sm) in 'Linux x86_64') ;; *) fail 3 'this script serves Linux on x86-64 only' ;; esac
    [ -r "$ROOT/etc/os-release" ] || fail 3 'cannot read the operating system description'
    system=$(sed -n 's/^ID=//p' "$ROOT/etc/os-release" | tr -d '\042\047')
    case $system in ubuntu | debian) FAMILY=apt ;; fedora) FAMILY=dnf ;; *) fail 3 'this operating system is not supported' ;; esac
    if [ "$reuse" = no ]; then
        free=$(df -Pk "$ROOT/usr" | awk 'NR == 2 { print $4 }')
        case $free in '' | *[!0-9]*) fail 5 'cannot check free space under /usr' ;; esac
        [ "$free" -ge 512000 ] || fail 5 '500 MiB free under /usr is needed before the download'
    fi
    [ ! -e "$CONFIG" ] || HAD_CONFIG=yes
    [ ! -e "$LOCK" ] || HAD_LOCK=yes
    [ ! -e "$RECORDS" ] || HAD_RECORDS=yes
    [ ! -e "$FEATURES" ] || HAD_FEATURES=yes
    STAGE=$(mktemp -d "$ROOT/usr/lib/.porelo-gvisor.XXXXXXXXXX") || fail 5 'cannot make a private temporary directory'
    if [ "$reuse" = no ]; then
        fetch() {
            run curl --disable --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
                --proxy '' --noproxy '*' --connect-timeout 30 --max-time 600 --speed-limit 1024 --speed-time 60 \
                -o "$STAGE/archive" "$1"
        }
        if ! fetch "$ARCHIVE_URL"; then
            note 'the first download failed; asking the pinned mirror'
            fetch "$MIRROR/pinned/$ARCHIVE_SHA256/${ARCHIVE_URL##*/}" || fail 5 'the archive download failed at both sources'
        fi
        actual=$(sha256sum "$STAGE/archive") || fail 5 'the archive digest could not be read'
        [ "${actual%% *}" = "$ARCHIVE_SHA256" ] || fail 5 'the archive digest differs from the pin; nothing was unpacked'
        [ "$(stat -c %s -- "$STAGE/archive")" = "$ARCHIVE_BYTES" ] || fail 5 'the archive size differs from the pin'
        # Install only the decompressor, from the system's sources, after authenticating the archive.
        # apt's dpkg timeout does not cover the lists lock: its retry budget is also 300 seconds,
        # fixed because this preparation runs before any configuration can supply a time factor.
        if ! has_zstd; then
            if [ "$FAMILY" = apt ]; then
                DEBIAN_FRONTEND=noninteractive
                export DEBIAN_FRONTEND
                apt_update
                run apt-get -o "DPkg::Lock::Timeout=$LOCK_SECONDS" install -y -qq zstd || fail 5 'zstd could not be installed'
            else
                run dnf install -y -q zstd || fail 5 'zstd could not be installed'
            fi
        fi
        run mkdir "$STAGE/release" || fail 5 'cannot make the release directory'
        run tar --zstd --extract --file "$STAGE/archive" --directory "$STAGE/release" \
            --no-same-owner --no-same-permissions || fail 5 'the archive could not be unpacked'
        # The checked archive must still contain only ordinary files and directories, all owned by
        # root; no recursive operation below follows a link from an archive.
        safe_tree "$STAGE/release" || fail 5 'the archive contains unsafe files or permissions'
        whole_release "$STAGE/release" || fail 5 'the archive is missing the runtime or its helpers'
        run chmod -R go-w "$STAGE/release" || fail 5 'cannot protect the release permissions'
        run chown -R "$OWNER:$GROUP" "$STAGE/release" || fail 5 'cannot set the release ownership'
        if [ ! -d "$BASE" ]; then
            BASE_CREATED=yes
            run install -d -m 0755 "$BASE" || fail 5 'cannot make the installation directory'
        fi
        [ "$(stat -c %d -- "$BASE")" = "$(stat -c %d -- "$STAGE")" ] || fail 5 'the release and its current link must be on the same filesystem'
        if [ -e "$BASE/$RELEASE" ]; then
            processes_from "$BASE/$RELEASE"
            [ "$busy" = no ] || fail 75 'the incomplete release is in use; nothing was changed'
            run mv -T -- "$BASE/$RELEASE" "$STAGE/previous-release" || fail 5 'cannot preserve the incomplete release'
        fi
        NEW_RELEASE=yes
        run mv -T -- "$STAGE/release" "$BASE/$RELEASE" || fail 5 'cannot publish the release directory'
    else
        note "gVisor $RELEASE is complete; repairing its lock metadata in place"
        [ "$(stat -c %d -- "$BASE")" = "$(stat -c %d -- "$STAGE")" ] || fail 5 'the current link must be on the installation filesystem'
    fi
    if [ "$HAD_CONFIG" = yes ]; then run cp -p -- "$CONFIG" "$STAGE/previous-config" || fail 5 'cannot preserve the feature configuration'; fi
    CONFIG_TMP=$(mktemp "$ROOT/etc/tmpfiles.d/.porelo-gvisor.XXXXXXXXXX") || fail 5 'cannot make a private feature configuration'
    # Keep the temporary file in the transaction's cleanup as well, even if a write fails.
    if ! printf '%s\n' "$CONFIG_BODY" >"$CONFIG_TMP" || ! chmod 0644 "$CONFIG_TMP"; then
        rm -f -- "$CONFIG_TMP"
        fail 5 'cannot write the feature configuration'
    fi
    CONFIG_CHANGED=yes
    if ! run mv -Tf -- "$CONFIG_TMP" "$CONFIG"; then
        rm -f -- "$CONFIG_TMP"
        fail 5 'cannot publish the feature configuration'
    fi
    run systemd-tmpfiles --create "$CONFIG" || fail 5 'the feature lock could not be created'
    run ln -s "$RELEASE" "$STAGE/current" || fail 5 'cannot prepare the current link'
    # The rename is the commit. A signal between it and the journal update must not remove the
    # release it just selected. Ignore catchable signals only across this single atomic step.
    trap '' HUP INT TERM
    if ! run mv -Tf -- "$STAGE/current" "$BASE/current"; then
        trap 'exit 5' HUP INT TERM
        fail 5 'cannot switch the current release'
    fi
    COMMITTED=yes
    ACTIVE=$RELEASE
    CHANGED=true
    trap 'exit 5' HUP INT TERM
    collect_old
    note "gVisor $RELEASE installed"
else
    pending_removals
    if [ "$STATE" = absent ] && [ "$pending" = no ]; then
        note 'gVisor absent; nothing changed'
        exit 0
    fi
    # A missing lock cannot authorize removing a runtime. Once its folder is gone, a later
    # removal may finish metadata deletion even if the previous run already deleted the lock.
    if [ -d "$BASE" ]; then
        [ -f "$LOCK" ] || fail 69 'the feature lock is missing; install first, then remove: sudo /usr/share/porelo/setup/porelo-gvisor.sh install; sudo /usr/share/porelo/setup/porelo-gvisor.sh remove'
    fi
    if [ -f "$LOCK" ]; then
        taken=0
        run porelo feature take gvisor --until-pid "$$" || taken=$?
        case $taken in
        0) TAKEN=yes ;;
        75) fail 75 'gVisor is held; nothing was removed' ;;
        *) fail 69 'the gVisor feature lock could not be checked; nothing was removed' ;;
        esac
    fi
    if [ -d "$BASE" ]; then
        processes_from "$BASE"
        [ "$busy" = no ] || fail 75 'a process runs from the gVisor installation; nothing was removed'
        STAGE=$(mktemp -d "$ROOT/usr/lib/.porelo-gvisor-remove.XXXXXXXXXX") || fail 5 'cannot make a private removal directory'
        [ "$(stat -c %d -- "$BASE")" = "$(stat -c %d -- "$STAGE")" ] || fail 5 'removal needs a rename within the installation filesystem'
        # The folder rename commits removal. --no-copy also refuses EXDEV within one device.
        trap '' HUP INT TERM
        if ! run mv --no-copy -T -- "$BASE" "$STAGE/removed-base"; then
            trap 'exit 5' HUP INT TERM
            fail 5 'cannot rename the installation for removal'
        fi
        COMMITTED=yes
        CHANGED=true
        trap 'exit 5' HUP INT TERM
    else
        trap '' HUP INT TERM
        COMMITTED=yes
        CHANGED=true
        trap 'exit 5' HUP INT TERM
    fi
    run rm -f -- "$CONFIG" || fail 5 'removal committed; feature configuration deletion failed'
    run rm -rf -- "$RECORDS" || fail 5 'removal committed; feature records deletion failed'
    run rm -f -- "$LOCK" || fail 5 'removal committed; feature lock deletion failed'
    # Keep the private removal directory as the retry marker until all metadata is gone.
    if [ -d "$FEATURES" ] && [ -z "$(find "$FEATURES" -mindepth 1 -maxdepth 1 -print -quit)" ]; then
        run rmdir -- "$FEATURES" || fail 5 'removal committed; cannot remove the empty features directory'
    fi
    pending_removals
    for retired in "$ROOT/usr/lib"/.porelo-gvisor-remove.*; do
        [ -d "$retired" ] || continue
        run rm -rf -- "$retired" || fail 5 'removal committed; retired runtime deletion failed'
    done
    STAGE=
    note 'Stopped gVisor tasks keep their files and start again once gVisor is installed again.'
    note 'gVisor removed; zstd stays for other programs'
fi
