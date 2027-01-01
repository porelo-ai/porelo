# shellcheck shell=sh
# The repository key's fingerprint, as doc/getting-started.md gives it.
KEY_FINGERPRINT=BF27A2FA637F505CAFBE431768D19D175D904415

say() { printf '\n== %s ==\n' "$1"; }
note() { printf '   %s\n' "$1"; }

# Every command goes through this, so --show prints exactly what would run and nothing is done
# that the person was not shown. That is the reason they are willing to give this script root.
run() {
    printf '   $ %s\n' "$*"
    [ "$SHOW" = yes ] && return 0
    "$@" 8>&-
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

# Every installed package's name, one on each line; on Debian with its architecture beside it too, as the
# package manager names one of a foreign architecture.
installed_names() {
    if [ "$FAMILY" = apt ]; then
        # Kept first: a pipe would lose that the question failed, and nothing would seem installed.
        all_names=$(dpkg-query -W -f='${db:Status-Abbrev}|${Package}|${Architecture}\n') || return 1
        printf '%s\n' "$all_names" |
            awk -F'|' 'substr($1, 2, 1) == "i" { print $2; print $2 ":" $3 }'
    else
        rpm -qa --qf '%{NAME}\n'
    fi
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
        dnf -q repoquery --whatprovides "$1" | grep -q .
    fi
}

# Says an installed package older than the repository offers, and leaves it: this prepares a machine,
# it does not update one.
say_when_older() { # package...
    if [ "$FAMILY" = apt ]; then
        for package in "$@"; do
            have="$(dpkg-query -W -f='${Version}' "$package" 2>/dev/null || true)"
            offered="$(LC_ALL=C apt-cache policy "$package" 2>/dev/null | sed -n 's/^ *Candidate: *//p')"
            if [ -n "$have" ] && [ -n "$offered" ] && [ "$offered" != "(none)" ] &&
                dpkg --compare-versions "$have" lt "$offered" 2>/dev/null; then
                note "$package $have is installed and the repository offers $offered; run your package manager to take it"
            fi
        done
    else
        # Asked once for all of them: each question reads the whole package lists again.
        answered=0
        newer="$(dnf -q check-update "$@")" || answered=$?
        if [ "$answered" != 0 ] && [ "$answered" != 100 ]; then
            note "cannot tell whether the repository offers newer than the installed $*: dnf check-update ended $answered"
            return 0
        fi
        for package in "$@"; do
            ! printf '%s\n' "$newer" | grep -q -F -e "$(rpm -q --qf '%{NAME}.%{ARCH}\n' --whatprovides "$package" | sed 1q) " ||
                note "$package $(rpm -q --qf '%{VERSION}-%{RELEASE}' --whatprovides "$package") is installed and the repository offers newer; run your package manager to take it"
        done
    fi
}

# Refreshes the package lists. A fresh server often holds their lock itself for a while, and a mirror may
# not answer at once, so it is tried again before it is given up.
refresh_lists() {
    if [ "$FAMILY" = apt ]; then
        set -- apt-get -o DPkg::Lock::Timeout=300 -o Acquire::Retries=5 update -qq
    else
        set -- dnf makecache -q
    fi
    pause=5
    until run "$@"; do
        if [ "$pause" -gt 80 ]; then
            echo "porelo-setup: the package lists cannot be refreshed; what is wrong stands above" >&2
            exit 5
        fi
        note "trying again in $pause seconds"
        sleep "$pause"
        pause=$((pause * 2))
    done
}

# The packages an install would newly bring, dependencies included, one name on each line, as the package
# manager's own trial run says them. One that is only raised was there before and is not named.
newly_installed() { # package...
    if [ "$FAMILY" = apt ]; then
        # 'Inst name (new ...' for a new one, 'Inst name [old] (new ...' for one that is raised.
        # shellcheck disable=SC2086
        trial="$(LC_ALL=C $INSTALL -s $INSTALL_CHOICE "$@" 8>&-)" || return 1
        printf '%s\n' "$trial" | awk '$1 == "Inst" && $3 ~ /^\(/ { print $2 }'
    else
        # It ends 1 because nobody agreed, as it does when it found no answer; the heading tells them apart.
        # shellcheck disable=SC2086
        trial="$(LC_ALL=C COLUMNS=400 ${INSTALL% -y -q} --assumeno $INSTALL_CHOICE "$@" 8>&- 2>&1)" || true
        case "$trial" in
        *Installing:*) ;;
        *)
            printf '%s\n' "$trial" >&2
            return 1
            ;;
        esac
        printf '%s\n' "$trial" | awk '
            /^[A-Z][A-Za-z ]*:$/ { new = ($1 == "Installing" || $1 == "Installing:") }
            new && /^ [^ ]/ { print $1 }'
    fi
}

# Installs what is missing. A server may refuse a package once and serve it a minute later, so it is tried again; that
# it can be installed at all, the trial run said before.
install_missing() {
    for pause in 5 20 60 none; do
        # shellcheck disable=SC2086
        ! run $INSTALL $INSTALL_CHOICE$missing || return 0
        [ "$pause" != none ] || break
        note "trying again in $pause seconds"
        sleep "$pause"
    done
    echo "porelo-setup:$missing could not be installed; what is wrong stands above. Check that the package sources answer, then run this again" >&2
    exit 5
}

# Installs those of the packages that are missing, under the part's name.
ensure() { # part package...
    part="$1"
    shift
    missing=
    present=
    for package in "$@"; do
        if is_installed "$package"; then
            present="$present $package"
        else
            missing="$missing $package"
        fi
    done
    # shellcheck disable=SC2086
    [ -z "$present" ] || say_when_older $present
    if [ -n "$missing" ]; then
        if [ "$SHOW" = yes ]; then
            note "a real run first writes a line for each new package, dependencies included, into $RECORD"
        else
            # shellcheck disable=SC2086
            new="$(newly_installed $missing)" || {
                echo "porelo-setup:$missing cannot be installed; what is wrong stands above" >&2
                exit 5
            }
            for package in $new; do
                add_line "\"package\",\"name\":\"$package\""
            done
        fi
        install_missing
        changed "$part"
    else
        note "$* already there"
    fi
}
