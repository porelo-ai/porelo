#!/bin/sh
#
# Prepares a machine to run Porelo. Run as root, once, on a machine that has nothing.
#
# This is the one piece of Porelo that is a file rather than a call: everything else goes through
# the daemon, and a machine being prepared has no daemon yet, no packages, and no user for the
# daemon to run as.
#
# Usage:  porelo-setup.sh [options]
#
#   --user <name>       The account tasks run as. Default: agents
#   --distribution <d>  Which published distribution to install from. Default: the one the
#                       installed Porelo came from, snapshots for a snapshot, else releases
#   --with-gvisor       Also install the pinned gVisor runtime
#   --with <package>    Also install this package. May be given several times.
#   --without account   Makes no account, linger or subordinate ids
#   --without porelo    Installs no package of Porelo: only the package key, the source and podman's parts
#   --without filter    Leaves out the feature 'filter', the message filter, which every installation
#                       has unless this is given. Unsafe: without it nothing a task sends is
#                       screened. Asked to be confirmed at a terminal; elsewhere it is kept unless
#                       --unsafe-confirmed is given as well
#   --unsafe-confirmed  Confirms --without filter without asking, knowing that nothing a task sends
#                       is then screened
#   --between-users off
#                       Removes what an earlier version set up for messaging between the Unix users
#                       of this machine. 'on' is retired with the spool transport that used it.
#   --list              Print what this machine could install, install nothing, and stop
#   --inspect           Print what is on this machine as one JSON object, change nothing, and stop. Needs no root
#   --close-server      Also close the firewall but for SSH and let only keys log in, on a server of one's own.
#                       Never done unless this is given
#   --take-off          Take Porelo off this machine by the record of what was added. With --show print the
#                       answer before it as one JSON object, and change nothing
#   --only-account <name>
#                       With --take-off: take off this account's part alone
#   --shown <sha256>    With --take-off: the digest of the answer that was shown. Where the answer is another
#                       one by now, nothing is changed
#   --undo <what>       With --take-off: also undo 'firewall' or 'ssh'. May be given twice
#   --json              One JSON object on stdout, for a program rather than a person: with --list what
#                       could be installed, else {"v", "changed", "parts"}, naming what this run changed
#   --show              Print every command and run none of them
#   --os-release <file> Read the system description from here instead of /etc/os-release
#   --help              This text
#
# What is installed: Porelo, and the feature 'filter', the message filter, in every installation
# unless it is left out after a warning and a confirmation. Without the filter nothing a task sends
# is screened, which is the point of it. Agents and transports are chosen - '--list' says what there
# is, '--with' installs them. A project messages only through a transport it configures; without one its
# tasks work alone.
#
# Exit codes, which a caller may rely on:
#   0  the machine is prepared, or already was
#   2  the arguments do not make sense
#   3  this operating system is not one Porelo knows how to prepare
#   4  not running as root
#   5  a check failed, and the machine is not usable as it stands; or the record of what was added
#      cannot be trusted
#   6  systemd is not running here, which Porelo needs; nothing was changed
#   7  something blocks taking Porelo off, named in the answer; nothing was changed
#   8  what taking off would do is no longer what --shown names; nothing was changed
#  75  another change of this machine runs; nothing was changed, try again later
#
# Running it twice is safe and changes nothing the second time, and says so as its last line. It
# installs what is missing and upgrades nothing: an installed package older than the repository offers
# is said, and stays. What it adds it writes into /var/lib/porelo/added.jsonl first, one line for each
# thing; what was there before gets no line.
set -eu

USER_NAME=agents
DISTRIBUTION=
SHOW=no
LIST=no
JSON=no
BETWEEN=
WITH=
WITH_GVISOR=no
FILTER_WANTED=yes
UNSAFE_CONFIRMED=no
OS_RELEASE=/etc/os-release
BASE=https://fuinorg.jfrog.io/artifactory
ACCOUNT_WANTED=yes
PORELO_WANTED=yes
INSPECT=no
TAKE_OFF=no
ONLY_ACCOUNT=
SHOWN=
UNDO=
CLOSE_SERVER=no

read_options() {
    while [ $# -gt 0 ]; do
        case "$1" in
        --user)
            USER_NAME="${2:?--user needs a name}"
            shift 2
            ;;
        --distribution)
            DISTRIBUTION="${2:?--distribution needs a name}"
            shift 2
            ;;
        --with-gvisor)
            WITH_GVISOR=yes
            shift
            ;;
        --with)
            WITH="$WITH ${2:?--with needs a package name}"
            shift 2
            ;;
        --without)
            case "${2:?--without needs a feature}" in
            filter) FILTER_WANTED=no ;;
            account) ACCOUNT_WANTED=no ;;
            porelo) PORELO_WANTED=no ;;
            *)
                echo "porelo-setup: --without takes 'filter', 'account' or 'porelo', not '$2'" >&2
                exit 2
                ;;
            esac
            shift 2
            ;;
        --unsafe-confirmed)
            UNSAFE_CONFIRMED=yes
            shift
            ;;
        --between-users)
            BETWEEN="${2:?--between-users needs 'on' or 'off'}"
            shift 2
            ;;
        --list)
            LIST=yes
            shift
            ;;
        --json)
            JSON=yes
            shift
            ;;
        --show)
            SHOW=yes
            shift
            ;;
        --inspect)
            INSPECT=yes
            shift
            ;;
        --take-off)
            TAKE_OFF=yes
            shift
            ;;
        --only-account)
            ONLY_ACCOUNT="${2:?--only-account needs a name}"
            shift 2
            ;;
        --shown)
            SHOWN="${2:?--shown needs the digest of an answer}"
            shift 2
            ;;
        --undo)
            case "${2:?--undo needs 'firewall' or 'ssh'}" in
            firewall | ssh) UNDO="$UNDO $2" ;;
            *)
                echo "porelo-setup: --undo takes 'firewall' or 'ssh', not '$2'" >&2
                exit 2
                ;;
            esac
            shift 2
            ;;
        --close-server)
            CLOSE_SERVER=yes
            shift
            ;;
        --os-release)
            OS_RELEASE="${2:?--os-release needs a file}"
            shift 2
            ;;
        --help)
            sed -n '2,/^# Running it twice/p' "$0" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            echo "porelo-setup: unexpected argument '$1'" >&2
            exit 2
            ;;
        esac
    done

    # With --json, stdout is reserved for the one object a program parses, so everything a person
    # would read moves to stderr. File descriptor 3 stays pointed at the real stdout, and only the
    # JSON is written there.
    if [ "$JSON" = yes ] || [ "$TAKE_OFF" = yes ]; then
        exec 3>&1 1>&2
    else
        exec 3>&1
    fi
}

# The modes that answer or take off stand alone, and an option without the one it belongs to is refused
# rather than passed over: a caller that meant to take off must never prepare instead.
refuse_unfit_options() {
    modes=0
    for mode in "$LIST" "$INSPECT" "$TAKE_OFF" "$CLOSE_SERVER"; do
        [ "$mode" = no ] || modes=$((modes + 1))
    done
    # Retired with the spool transport, which was the only thing that carried a message between two
    # accounts here. Two accounts message through a transport that keeps a conversation.
    case "$BETWEEN" in
    '' | off | retired-on) ;;
    on)
        echo "porelo-setup: --between-users on is retired with the spool transport; accounts message each" >&2
        echo "other through a transport that keeps a conversation, installed with --with" >&2
        exit 2
        ;;
    *)
        echo "porelo-setup: --between-users takes 'on' or 'off', not '$BETWEEN'" >&2
        exit 2
        ;;
    esac
    unfit=
    if [ "$modes" -gt 1 ]; then
        unfit="--list, --inspect, --take-off and --close-server exclude each other"
    elif [ "$TAKE_OFF" = no ] && [ -n "$ONLY_ACCOUNT$UNDO$SHOWN" ]; then
        unfit="--only-account, --shown and --undo belong to --take-off"
    elif [ -n "$ONLY_ACCOUNT" ] && [ -n "$UNDO" ]; then
        unfit="--undo concerns the whole machine, which --only-account leaves as it is"
    elif [ "$PORELO_WANTED" = no ] && [ -n "$WITH" ]; then
        unfit="--with installs what needs porelo, which --without porelo leaves out"
    fi
    for name in "$USER_NAME" "$ONLY_ACCOUNT"; do
        # A number would be taken for a uid, a leading '-' for an option, and the record holds no other.
        case "$name" in
        '') ;;
        -* | *[!A-Za-z0-9._+@~-]*) unfit="'$name' is no name of an account" ;;
        *[!0-9]*) ;;
        *) unfit="'$name' is a number, and an account is given by its name" ;;
        esac
    done
    if [ -n "$unfit" ]; then
        echo "porelo-setup: $unfit" >&2
        exit 2
    fi
}
