# shellcheck shell=sh
install_porelo() {
    # The feature 'filter', on by default in every installation, because without it nothing a task sends
    # is screened. Left out only when asked, after a warning that says why that is unsafe, and only once
    # that is confirmed: at a terminal by typing it, elsewhere by --unsafe-confirmed. Which transport
    # carries messages is the machine's choice ('--with'), and a project messages only through one it
    # configures.
    say "the feature 'filter', the message filter"
    if [ "$FILTER_WANTED" = no ]; then
        {
            echo "porelo-setup: leaving out the message filter is unsafe."
            echo "   Without it nothing a task sends is screened: what an agent writes to a person, to"
            echo "   another task or into a review would leave as it wrote it, a secret or an instruction"
            echo "   meant for someone else included. Porelo then exchanges no message between tasks."
        } >&2
        if [ "$UNSAFE_CONFIRMED" = yes ]; then
            note "left out, as --unsafe-confirmed says"
        elif [ "$SHOW" != yes ] && [ -t 0 ]; then
            printf '   Leave out the message filter anyway? Type "unsafe" to confirm: ' >&2
            ANSWER=
            read -r ANSWER || ANSWER=
            if [ "$ANSWER" = unsafe ]; then
                note "left out, as confirmed"
            else
                FILTER_WANTED=yes
                note "not confirmed, so the message filter stays selected" >&2
            fi
        else
            FILTER_WANTED=yes
            note "not confirmed - nobody to ask and no --unsafe-confirmed - so the message filter stays selected" >&2
        fi
    fi
    say "Porelo"
    # Plain install, deliberately not '--reinstall'. This script prepares a machine; it does not
    # update one. '--reinstall' fails outright on a machine carrying a version the repository does not
    # have - a local build, say - and it would make running this twice do work the second time.
    # Re-fetching a snapshot whose version string did not change is 'apt install --reinstall porelo',
    # and that belongs in an operator's hands, not here.
    # The virtual package the message filter adapter provides; named once, here.
    FILTER_PACKAGE=porelo-message-filter
    FILTER_WAS=no
    is_installed "$FILTER_PACKAGE" && FILTER_WAS=yes
    if [ "$FILTER_WANTED" = no ]; then
        # porelo recommends the filter, so the confirmed choice installs it without its recommendations
        # and names the others it recommends in the same install: only the filter stays out.
        if [ "$FAMILY" = apt ]; then
            INSTALL_CHOICE=--no-install-recommends
        else
            INSTALL_CHOICE=--setopt=install_weak_deps=False
        fi
        # Each only when the channel offers it: a name it does not have refuses the whole install.
        # --show never refreshed the channel's lists, so it names every ecosystem adapter unasked.
        if [ "$SHOW" = yes ]; then
            note "a real run names each ecosystem adapter only if the channel offers it"
        fi
        RECOMMENDED=
        for adapter in porelo-ecosystem-maven porelo-ecosystem-gradle porelo-ecosystem-npm \
            porelo-ecosystem-pip porelo-ecosystem-flutter; do
            if [ "$SHOW" = yes ] || offered "$adapter"; then
                RECOMMENDED="$RECOMMENDED $adapter"
            else
                note "$adapter is not offered here, so it is left out"
            fi
        done
        # Only the deb recommends the host collection, which is built as no rpm.
        if [ "$FAMILY" = apt ] && offered porelo-host-collection; then
            RECOMMENDED="$RECOMMENDED porelo-host-collection"
        fi
        # shellcheck disable=SC2086
        ensure porelo porelo $RECOMMENDED
        INSTALL_CHOICE=
    else
        ensure porelo porelo
    fi

    say "the message filter"
    MESSAGING=no
    if [ "$FILTER_WANTED" = no ]; then
        if is_installed "$FILTER_PACKAGE"; then
            note "the message filter is already installed; this prepares a machine and removes nothing"
            MESSAGING=yes
        fi
    elif is_installed "$FILTER_PACKAGE" || offered "$FILTER_PACKAGE"; then
        ensure filter "$FILTER_PACKAGE"
        # Recommended by porelo, so its install may have brought it.
        if [ "$FILTER_WAS" = no ]; then
            changed filter
        fi
        MESSAGING=yes
    else
        note "not published yet - this machine can run tasks but not exchange messages"
    fi

    if [ -n "$WITH" ]; then
        say "what you asked for"
        # shellcheck disable=SC2086
        ensure with $WITH
    fi
}

install_gvisor() {
    say "gVisor"
    # The package brings it; this script may have been fetched on its own.
    GVISOR_SCRIPT=/usr/share/porelo/setup/porelo-gvisor.sh
    if [ ! -f "$GVISOR_SCRIPT" ]; then
        # Only beside a script that was given as a file: read from standard input, $0 names the shell, and
        # the folder would be whatever the caller stands in.
        case "${0##*/}" in
        porelo-setup*.sh) GVISOR_SCRIPT="$(dirname "$0")/porelo-gvisor.sh" ;;
        esac
    fi
    if [ "$SHOW" = yes ]; then
        if [ -f "$GVISOR_SCRIPT" ]; then
            sh "$GVISOR_SCRIPT" install --show || exit 5
        else
            note "porelo brings the script; once it is installed, 'sh $GVISOR_SCRIPT install --show' prints its commands"
        fi
        changed gvisor
    else
        GVISOR_ANSWER=$(sh "$GVISOR_SCRIPT" install --json) || {
            echo "porelo-setup: gVisor could not be installed; what is wrong stands above" >&2
            exit 5
        }
        case "$GVISOR_ANSWER" in
        '{"v":1,"changed":true,'*) changed gvisor ;;
        '{"v":1,"changed":false,'*) note "gVisor already there" ;;
        *)
            echo "porelo-setup: gVisor returned an unreadable answer" >&2
            exit 5
            ;;
        esac
    fi
}
