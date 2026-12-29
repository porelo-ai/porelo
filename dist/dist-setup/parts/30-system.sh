# shellcheck shell=sh
read_system() {
    [ -r "$OS_RELEASE" ] || {
        echo "porelo-setup: cannot read $OS_RELEASE" >&2
        exit 3
    }
    # What the file leaves out is not taken from the caller's environment.
    unset ID ID_LIKE VERSION_ID PRETTY_NAME NAME
    # Without a slash the shell looks for the file on the PATH.
    case "$OS_RELEASE" in
    */*) ;;
    *) OS_RELEASE="./$OS_RELEASE" ;;
    esac
    # shellcheck disable=SC1090
    . "$OS_RELEASE"
    ID="${ID:-unknown}"
    ID_LIKE="${ID_LIKE:-}"

    case " $ID $ID_LIKE " in
    *" debian "* | *" ubuntu "*) FAMILY=apt ;;
    *" fedora "* | *" rhel "*) FAMILY=dnf ;;
    *) FAMILY=none ;;
    esac
}

refuse_unknown_system() {
    if [ "$FAMILY" = none ]; then
        # Refused rather than attempted. A half-prepared machine is worse than an unprepared one,
        # because whatever runs next believes it.
        echo "porelo-setup: this is '${PRETTY_NAME:-$ID}', which Porelo does not know how to prepare." >&2
        echo "Prepare it by hand from doc/getting-started.md or -fedora.md, or ask for it to be added." >&2
        exit 3
    fi

    # Before anything is changed: the runtime's own script refuses every other system.
    if [ "$WITH_GVISOR" = yes ]; then
        case "$ID" in
        ubuntu | debian | fedora) ;;
        *)
            echo "porelo-setup: gVisor is not served on '${PRETTY_NAME:-$ID}'; run this without --with-gvisor" >&2
            exit 3
            ;;
        esac
    fi
}

choose_channel() {
    # The channel the installed Porelo came from, unless one was asked for. The script ships inside the
    # package and runs again on a machine that has Porelo; a fixed 'releases' would switch a snapshot
    # machine to releases on that second run, without anyone asking. Only asked, never changed, so it
    # runs under --show too.
    CHANNEL_WHY="as asked"
    if [ -z "$DISTRIBUTION" ]; then
        if [ "$FAMILY" = apt ]; then
            INSTALLED="$(dpkg-query -W -f='${Version}' porelo 2>/dev/null || true)"
        else
            INSTALLED="$(rpm -q --qf '%{VERSION}' porelo 2>/dev/null)" || INSTALLED=
        fi
        case "$INSTALLED" in
        *snapshot*) DISTRIBUTION=snapshots ;;
        *) DISTRIBUTION=releases ;;
        esac
        if [ -n "$INSTALLED" ]; then
            CHANNEL_WHY="as the installed porelo $INSTALLED"
        else
            CHANNEL_WHY="since no porelo is installed"
        fi
    fi
}

SYSTEMD_RUNNING=/run/systemd/system
require_systemd() {
    [ -d "$SYSTEMD_RUNNING" ] && return 0
    if [ "$SHOW" = yes ]; then
        note "systemd is not running here, so a real run stops before it changes anything"
        return 0
    fi
    echo "porelo-setup: systemd is not running here, and Porelo's daemon and its tasks need it." >&2
    echo "Nothing was changed. In WSL, systemd=true below [boot] in /etc/wsl.conf turns it on." >&2
    exit 6
}

require_root() {
    if [ "$SHOW" != yes ] && [ "$(id -u)" != 0 ]; then
        echo "porelo-setup: this has to run as root - it installs packages and makes a user." >&2
        exit 4
    fi
}
