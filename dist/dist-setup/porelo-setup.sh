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
#   --json              One JSON object on stdout, for a program rather than a person: with --list what
#                       could be installed, else {"changed", "parts"}, naming what this run changed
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
#   5  a check failed, and the machine is not usable as it stands
#
# Running it twice is safe and changes nothing the second time, and says so as its last line. It
# installs what is missing and upgrades nothing: an installed package older than the repository offers
# is said, and stays.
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
        *)
            echo "porelo-setup: --without takes the feature 'filter', not '$2'" >&2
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
if [ "$JSON" = yes ]; then
    exec 3>&1 1>&2
else
    exec 3>&1
fi

# The repository key's fingerprint, as doc/getting-started.md gives it.
KEY_FINGERPRINT=BF27A2FA637F505CAFBE431768D19D175D904415

say() { printf '\n== %s ==\n' "$1"; }
note() { printf '   %s\n' "$1"; }

# Every command goes through this, so --show prints exactly what would run and nothing is done
# that the person was not shown. That is the reason they are willing to give this script root.
run() {
    printf '   $ %s\n' "$*"
    [ "$SHOW" = yes ] && return 0
    "$@"
}

# What this run changed, or would under --show, by the name of each part.
PARTS=
changed() {
    case " $PARTS " in
    *" $1 "*) ;;
    *) PARTS="${PARTS:+$PARTS }$1" ;;
    esac
}

is_installed() { # package
    if [ "$FAMILY" = apt ]; then
        # Wanted or held, installed, and no error: 'iiR' needs a reinstall. Or another package provides
        # it, which a name --with gives may be.
        case "$(dpkg-query -W -f='${db:Status-Abbrev}' "$1" 2>/dev/null || true)" in
        ?i\ *) return 0 ;;
        esac
        dpkg-query -W -f='${db:Status-Abbrev}|${Provides}\n' 2>/dev/null |
            grep -Eq "^.i [^|]*\\|(.*, )?$1( |,|\$)"
        return
    fi
    rpm -q --whatprovides "$1" >/dev/null 2>&1
}

# Says whether the repository offers a package, or one that provides the name given, which a virtual
# name such as the message filter's is.
offered() { # package-or-virtual
    if [ "$FAMILY" = apt ]; then
        # A package of that very name has a candidate and no provider; a virtual name only providers.
        LC_ALL=C apt-cache policy "$1" 2>/dev/null |
            grep -Eq '^ *Candidate: *[^( ]' && return 0
        apt-cache showpkg "$1" 2>/dev/null | sed -n '/^Reverse Provides:/,$p' | tail -n +2 | grep -q .
    else
        dnf repoquery --whatprovides "$1" 2>/dev/null | grep -q .
    fi
}

# Says an installed package older than the repository offers, and leaves it: this prepares a machine,
# it does not update one.
say_when_older() { # package
    if [ "$FAMILY" = apt ]; then
        have="$(dpkg-query -W -f='${Version}' "$1" 2>/dev/null || true)"
        offered="$(LC_ALL=C apt-cache policy "$1" 2>/dev/null | sed -n 's/^ *Candidate: *//p')"
        if [ -n "$have" ] && [ -n "$offered" ] && [ "$offered" != "(none)" ] &&
            dpkg --compare-versions "$have" lt "$offered" 2>/dev/null; then
            note "$1 $have is installed and the repository offers $offered; run your package manager to take it"
        fi
    else
        answered=0
        dnf -q check-update "$1" >/dev/null 2>&1 || answered=$?
        if [ "$answered" = 100 ]; then
            note "$1 $(rpm -q --qf '%{VERSION}-%{RELEASE}' "$1") is installed and the repository offers newer; run your package manager to take it"
        elif [ "$answered" != 0 ]; then
            note "cannot tell whether the repository offers newer than the installed $1: dnf check-update ended $answered"
        fi
    fi
}

# Installs those of the packages that are missing, under the part's name.
ensure() { # part package...
    part="$1"
    shift
    missing=
    for package in "$@"; do
        if is_installed "$package"; then
            say_when_older "$package"
        else
            missing="$missing $package"
        fi
    done
    if [ -n "$missing" ]; then
        # shellcheck disable=SC2086
        run $INSTALL$missing
        changed "$part"
    else
        note "$* already there"
    fi
}

# ---------------------------------------------------------------- what this machine is

[ -r "$OS_RELEASE" ] || {
    echo "porelo-setup: cannot read $OS_RELEASE" >&2
    exit 3
}
# shellcheck disable=SC1090
. "$OS_RELEASE"
ID="${ID:-unknown}"
ID_LIKE="${ID_LIKE:-}"

case " $ID $ID_LIKE " in
*" debian "* | *" ubuntu "*) FAMILY=apt ;;
*" fedora "* | *" rhel "*) FAMILY=dnf ;;
*) FAMILY=none ;;
esac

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

# The channel the installed Porelo came from, unless one was asked for. The script ships inside the
# package and runs again on a machine that has Porelo; a fixed 'releases' would switch a snapshot
# machine to releases on that second run, without anyone asking. Only asked, never changed, so it
# runs under --show too.
CHANNEL_WHY="as asked"
if [ -z "$DISTRIBUTION" ]; then
    if [ "$FAMILY" = apt ]; then
        INSTALLED="$(dpkg-query -W -f='${Version}' porelo 2>/dev/null || true)"
    else
        INSTALLED="$(rpm -q --qf '%{VERSION}' porelo 2>/dev/null || true)"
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

if [ "$SHOW" != yes ] && [ "$(id -u)" != 0 ]; then
    echo "porelo-setup: this has to run as root - it installs packages and makes a user." >&2
    exit 4
fi

say "preparing ${PRETTY_NAME:-$ID} for Porelo, tasks running as '$USER_NAME'"

# ---------------------------------------------------------------- podman 5, before anything else

# Asked of this system's own package source before anything is installed: Porelo refuses podman 4,
# and a release that offers only podman 4 - Ubuntu 24.04 offers 4.9.3 - would otherwise be
# "prepared" into a machine 'porelo doctor' fails. Measured on a fresh 24.04 by the interface's
# wizard. Taking podman from a newer release is not an option either: on 24.04 it upgrades libc and
# some 150 packages with it. So the release is refused, by what it offers rather than by its name.
say "the podman this system offers"
if [ "$SHOW" = yes ]; then
    if [ "$FAMILY" = apt ]; then
        printf '   $ %s\n' "apt-get update -qq && apt-cache policy podman"
    else
        printf '   $ %s\n' "dnf -q repoquery --latest-limit=1 --queryformat '%{version}' podman"
    fi
    note "anything older than podman 5 stops here, before a package is installed"
else
    if [ "$FAMILY" = apt ]; then
        apt-get update -qq
        OFFERED="$(LC_ALL=C apt-cache policy podman | sed -n 's/^ *Candidate: *//p')"
    else
        OFFERED="$(dnf -q repoquery --latest-limit=1 --queryformat '%{version}' podman 2>/dev/null | tail -1)"
    fi
    # An epoch ('1:5.4.2') and a Debian revision ('5.4.2+ds1-2') both come after or before the major.
    OFFERED_MAJOR="$(printf '%s' "${OFFERED#*:}" | sed -n 's/^\([0-9][0-9]*\).*/\1/p')"
    if [ -z "$OFFERED_MAJOR" ] || [ "$OFFERED_MAJOR" -lt 5 ]; then
        echo "porelo-setup: ${PRETTY_NAME:-$ID} offers podman ${OFFERED:-nothing}, and Porelo needs podman 5 or newer." >&2
        echo "Nothing was installed. Ubuntu 26.04, Debian 13 and current Fedora offer it." >&2
        exit 3
    fi
    note "podman $OFFERED"
fi

# ---------------------------------------------------------------- packages

say "the packages Porelo shells out to"
if [ "$FAMILY" = apt ]; then
    export DEBIAN_FRONTEND=noninteractive
    INSTALL="apt-get install -y -qq"
    run apt-get update -qq
    # uidmap, slirp4netns, passt, fuse-overlayfs and crun are what rootless podman needs and what
    # a minimal image leaves out. podman itself and the rest come with the porelo package.
    ensure packages ca-certificates curl gnupg uidmap slirp4netns passt fuse-overlayfs crun
else
    INSTALL="dnf install -y -q"
    ensure packages ca-certificates curl gnupg2 shadow-utils slirp4netns passt fuse-overlayfs crun
fi

# ---------------------------------------------------------------- where Porelo comes from

say "the repository Porelo is published to"
note "distribution '$DISTRIBUTION', $CHANNEL_WHY"
if [ "$FAMILY" = apt ]; then
    if [ -f /usr/share/keyrings/porelo.gpg ]; then
        note "/usr/share/keyrings/porelo.gpg is already there"
    elif [ "$SHOW" = yes ]; then
        changed key
        printf '   $ %s\n' "curl -fsSL $BASE/api/security/keypair/porelo-packages/public -o <temporary file>"
        printf '   $ %s\n' "gpg --show-keys --with-colons <temporary file>   # must be $KEY_FINGERPRINT"
        printf '   $ %s\n' "gpg --dearmor -o /usr/share/keyrings/porelo.gpg < <temporary file>"
    else
        # Checked before it is trusted: the fingerprint is written here, apart from the server the
        # key comes from, so a changed key on that server is refused rather than installed.
        # A keyring of its own for reading it, so root's ~/.gnupg is neither made nor touched.
        KEY_FILE=$(mktemp)
        KEY_HOME=$(mktemp -d)
        curl -fsSL "$BASE/api/security/keypair/porelo-packages/public" -o "$KEY_FILE"
        if ! gpg --homedir "$KEY_HOME" --show-keys --with-colons "$KEY_FILE" 2>/dev/null |
            grep -q "^fpr:::::::::$KEY_FINGERPRINT:"; then
            rm -rf "$KEY_FILE" "$KEY_HOME"
            echo "porelo-setup: the repository key is not $KEY_FINGERPRINT; neither the key nor the repository was added" >&2
            exit 3
        fi
        # Dearmored, not the .asc: apt wants the binary form at that path, and the armored file
        # fails with a verification error that never mentions the format.
        gpg --homedir "$KEY_HOME" --dearmor -o /usr/share/keyrings/porelo.gpg <"$KEY_FILE"
        rm -rf "$KEY_FILE" "$KEY_HOME"
        changed key
        note "wrote /usr/share/keyrings/porelo.gpg, key $KEY_FINGERPRINT"
    fi
    SOURCE_LINE="deb [signed-by=/usr/share/keyrings/porelo.gpg] $BASE/porelo-dist-deb $DISTRIBUTION main"
    if [ -f /etc/apt/sources.list.d/porelo.list ] &&
        [ "$(cat /etc/apt/sources.list.d/porelo.list)" = "$SOURCE_LINE" ]; then
        note "/etc/apt/sources.list.d/porelo.list already says this"
    elif [ "$SHOW" = yes ]; then
        changed source
        printf '   $ %s\n' "echo '$SOURCE_LINE' > /etc/apt/sources.list.d/porelo.list"
    else
        changed source
        echo "$SOURCE_LINE" >/etc/apt/sources.list.d/porelo.list
        note "wrote /etc/apt/sources.list.d/porelo.list"
    fi
    run apt-get update -qq
    HAVE="apt-cache show"
    OFFERS="apt-cache policy porelo | grep -q porelo-dist-deb"
else
    REPO=/etc/yum.repos.d/porelo.repo
    REPO_BODY="[porelo]
name=Porelo
baseurl=$BASE/porelo-dist-rpm/$DISTRIBUTION
enabled=1
gpgcheck=0"
    if [ -f "$REPO" ] && [ "$(cat "$REPO")" = "$REPO_BODY" ]; then
        note "$REPO already says this"
    elif [ "$SHOW" = yes ]; then
        changed source
        printf '   $ %s\n' "write $REPO for $BASE/porelo-dist-rpm/$DISTRIBUTION"
    else
        changed source
        printf '%s\n' "$REPO_BODY" >"$REPO"
        note "wrote $REPO"
    fi
    run dnf makecache -q
    HAVE="dnf list --available"
    OFFERS="dnf repoquery --repo=porelo --qf %{name} porelo | grep -q porelo"
fi

# The repository has to actually serve Porelo, and this is where that is found out. On a machine
# that already has Porelo installed, the install below says "nothing to do" whether the repository
# works or not - so a misconfigured source would pass silently and be met later as a machine that
# cannot install an agent. Measured on Fedora, where exactly that happened.
if [ "$SHOW" = yes ]; then
    printf '   $ %s\n' "$OFFERS"
elif sh -c "$OFFERS" >/dev/null 2>&1; then
    note "the repository offers porelo"
else
    echo "porelo-setup: $BASE does not offer a 'porelo' package for this system." >&2
    echo "Nothing further would be installable from it. Check the address and the distribution" >&2
    echo "('$DISTRIBUTION'), then run this again." >&2
    exit 5
fi

# ---------------------------------------------------------------- what else this machine could have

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

if [ "$LIST" = yes ]; then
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
fi

# ---------------------------------------------------------------- Porelo itself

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
    WHOLE="$INSTALL"
    if [ "$FAMILY" = apt ]; then
        INSTALL="$INSTALL --no-install-recommends"
    else
        INSTALL="$INSTALL --setopt=install_weak_deps=False"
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
    INSTALL="$WHOLE"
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

if [ "$WITH_GVISOR" = yes ]; then
    say "gVisor"
    # The package brings it; this script may have been fetched on its own.
    GVISOR_SCRIPT=/usr/share/porelo/setup/porelo-gvisor.sh
    [ -f "$GVISOR_SCRIPT" ] || GVISOR_SCRIPT="$(dirname "$0")/porelo-gvisor.sh"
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
fi

# ---------------------------------------------------------------- the account tasks run as

say "the account tasks run as"
if id -u "$USER_NAME" >/dev/null 2>&1; then
    note "$USER_NAME exists"
else
    run useradd -m -s /bin/bash "$USER_NAME"
    changed account
fi

# Without linger, systemd stops everything the user owns when their last session ends - including
# conmon, so every task dies with exit 143 and its workspace is only reachable again by resuming.
if [ "$(loginctl show-user "$USER_NAME" --property=Linger 2>/dev/null)" = "Linger=yes" ]; then
    note "linger is already enabled, so a task survives the session ending"
else
    run loginctl enable-linger "$USER_NAME"
    changed linger
fi

# Rootless podman cannot map a container's users without these. useradd usually allocates them,
# and 'usually' is not something to find out later as a container that will not start.
if grep -q "^$USER_NAME:" /etc/subuid 2>/dev/null && grep -q "^$USER_NAME:" /etc/subgid 2>/dev/null; then
    note "subuid and subgid ranges are already allocated"
elif [ "$SHOW" = yes ]; then
    changed subids
    printf '   $ %s\n' "usermod --add-subuids 100000-165535 --add-subgids 100000-165535 $USER_NAME"
else
    run usermod --add-subuids 100000-165535 --add-subgids 100000-165535 "$USER_NAME"
    changed subids
fi

# ---------------------------------------------------------------- messaging between users

# Where a message crosses from one Unix user's installation to another's. Nothing here exists
# unless somebody asked for it: the default is that another user's mailbox is refused, and a
# machine where this was never run refuses every such send permanently.
SPOOL=/var/spool/porelo
SPOOL_TAKEN=no
GROUP=agents

drop_for() { # user
    install -d -m 1730 -o "$1" -g "$GROUP" "$SPOOL/drop/$1/tmp" "$SPOOL/drop/$1/new"
    # The mode lets the group drop a file in without listing or reading the directory; the sticky
    # bit stops one sender removing another's. The default ACL then hands each dropped file to the
    # recipient alone - without it a file arrives readable by the whole group.
    setfacl -d -m "user:$1:rw-" -m "group::---" -m "other::---" "$SPOOL/drop/$1/tmp" \
        "$SPOOL/drop/$1/new"
}

if [ "$BETWEEN" = on ]; then
    # Retired with the spool transport, which was the only thing that carried a message between two
    # accounts here. Two accounts message through a transport that keeps a conversation.
    echo "porelo-setup: --between-users on is retired with the spool transport; accounts message each" >&2
    echo "other through a transport that keeps a conversation, installed with --with" >&2
    exit 2
fi
if [ "$BETWEEN" = retired-on ]; then
    say "messaging between the users of this machine"
    if ! command -v setfacl >/dev/null 2>&1; then
        # Without a default ACL a dropped file is readable by every member of the group, which is
        # the one thing this scheme must not allow. Refused rather than built wrong.
        echo "porelo-setup: 'setfacl' is not installed, and without it a dropped message would be" >&2
        echo "readable by every member of '$GROUP'. Install acl and run this again." >&2
        exit 5
    fi
    if ! getent group "$GROUP" >/dev/null 2>&1; then
        run groupadd "$GROUP"
        changed between-users
    fi
    [ -d "$SPOOL/drop" ] || changed between-users
    run install -d -m 0755 -o root -g root "$SPOOL"
    run install -d -m 0755 -o root -g root "$SPOOL/drop"
    note "allowed"
elif [ "$BETWEEN" = off ]; then
    say "messaging between the users of this machine"
    if [ -d "$SPOOL" ]; then
        run rm -rf "$SPOOL"
        changed between-users
        SPOOL_TAKEN=yes
        note "taken back - every send between users is refused again"
    else
        note "was not allowed here"
    fi
elif [ -n "$BETWEEN" ]; then
    echo "porelo-setup: --between-users takes 'on' or 'off', not '$BETWEEN'" >&2
    exit 2
fi

if [ -d "$SPOOL/drop" ] && [ "$SPOOL_TAKEN" = no ]; then
    # Only where it was allowed: adding a user never turns this on, which is the difference
    # between a deliberate step and a side effect.
    say "this user's drop"
    if id -nG "$USER_NAME" 2>/dev/null | tr ' ' '\n' | grep -qx "$GROUP"; then
        note "$USER_NAME is already in '$GROUP'"
    else
        run usermod -a -G "$GROUP" "$USER_NAME"
        changed drop
    fi
    if [ -d "$SPOOL/drop/$USER_NAME/new" ]; then
        note "$SPOOL/drop/$USER_NAME is already there"
    elif [ "$SHOW" = yes ]; then
        changed drop
        printf '   $ %s\n' "install -d -m 1730 -o $USER_NAME -g $GROUP $SPOOL/drop/$USER_NAME/{tmp,new} with a default ACL"
    else
        drop_for "$USER_NAME"
        changed drop
        note "wrote $SPOOL/drop/$USER_NAME"
    fi
fi

# ---------------------------------------------------------------- what is left for the person

say "prepared"
[ "$SHOW" = yes ] || note "porelo $(porelo --version 2>/dev/null | awk '{print $2}')"
cat <<DONE

   What is left is one command, in $USER_NAME's own session and at a terminal (over ssh:
   'ssh -t'), because it belongs to that account and none of it can be done from root:

       porelo setup

   It registers the OCI hooks for that account, starts its daemon, and creates its vault -
   asking for the passphrase, which only a person may type. Each step only when it is not
   done, so running it again is safe. A root script starting another user's service would
   be either wrong or a lie about the session it runs in, and podman reads its hook
   descriptors per user, so root does not know whose configuration to write.

   'porelo doctor' is the real check. This script's exit code says the steps ran; only the
   daemon can say the machine works.

DONE
if [ "$MESSAGING" = yes ]; then
    cat <<MESSAGING_ON
   The message filter is installed. A project's tasks message each other, and anybody else, only
   through a transport the project configures ('--list' says which there are, '--with' installs
   one); without one, its tasks work alone.
MESSAGING_ON
else
    cat <<MESSAGING_OFF
   This machine can run tasks. It cannot exchange messages between tasks: the message
   filter is not installed, and Porelo sends nothing without one.
MESSAGING_OFF
fi

# The last word, so a person and a playbook need read nothing above it. A package list refreshed is no
# change: it says nothing of what this machine runs.
if [ "$SHOW" = yes ]; then
    NOTHING="nothing would change"
    SOME="would change: "
else
    NOTHING="nothing changed"
    SOME="changed: "
fi
printf '\n'
if [ -z "$PARTS" ]; then
    echo "$NOTHING"
else
    echo "$SOME$PARTS"
fi
if [ "$JSON" = yes ]; then
    if [ -z "$PARTS" ]; then
        printf '{"changed":false,"parts":[]}\n' >&3
    else
        printf '{"changed":true,"parts":["%s"]}\n' "$(printf '%s' "$PARTS" | sed 's/ /","/g')" >&3
    fi
fi
