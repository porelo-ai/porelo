# shellcheck shell=sh
# What --inspect answers: one line of JSON about this machine. Nothing is changed and no file is written, and what
# cannot be read is left out rather than told as absent.

# Where the machine says which accounts linger.
LINGER_DIRECTORY=/var/lib/systemd/linger

# Prints a text from the machine as a JSON string. Every such text goes through here. The answer is ASCII alone:
# control characters and everything beyond ASCII are written as \u, a byte that is no valid UTF-8 as U+FFFD.
json_text() { # text
    # shellcheck disable=SC2046
    set -- $(printf '%s' "$1" | od -An -v -tu1)
    escaped=
    while [ $# -gt 0 ]; do
        byte=$1
        shift
        if [ "$byte" -ge 32 ] && [ "$byte" -lt 127 ]; then
            case "$byte" in
            34 | 92) escaped="$escaped\\0134" ;;
            esac
            escaped="$escaped\\0$((byte / 64))$((byte / 8 % 8))$((byte % 8))"
            continue
        fi
        # How many bytes follow, the bits this one gives, and the smallest number that needs so many.
        follow=0 point=$byte least=0
        if [ "$byte" -ge 240 ] && [ "$byte" -le 244 ]; then
            follow=3 point=$((byte - 240)) least=65536
        elif [ "$byte" -ge 224 ] && [ "$byte" -lt 240 ]; then
            follow=2 point=$((byte - 224)) least=2048
        elif [ "$byte" -ge 194 ] && [ "$byte" -lt 224 ]; then
            follow=1 point=$((byte - 192)) least=128
        elif [ "$byte" -ge 128 ]; then
            point=65533
        fi
        if [ "$follow" -gt 0 ]; then
            valid=yes taken=0
            [ $# -ge "$follow" ] || valid=no
            for next in "$@"; do
                [ "$taken" -lt "$follow" ] || break
                [ "$next" -ge 128 ] && [ "$next" -lt 192 ] || valid=no
                point=$((point * 64 + next % 64)) taken=$((taken + 1))
            done
            if [ "$valid" = yes ] && [ "$point" -ge "$least" ] && [ "$point" -le 1114111 ] &&
                { [ "$point" -lt 55296 ] || [ "$point" -gt 57343 ]; }; then
                shift "$follow"
            else
                point=65533
            fi
        fi
        if [ "$point" -gt 65535 ]; then
            point=$((point - 65536))
            escaped="$escaped\\0134$(printf 'u%04x' $((55296 + point / 1024)))"
            point=$((56320 + point % 1024))
        fi
        escaped="$escaped\\0134$(printf 'u%04x' "$point")"
    done
    printf '"%b"' "$escaped"
}

# Prints a whole number above zero, and nothing for anything else.
whole_number() { # text
    case "$1" in
    '' | 0* | *[!0-9]*) ;;
    *) printf '%s' "$1" ;;
    esac
}

# Whether a path is there, a link itself included: yes, no, or unknown where that cannot be read, which 'test' says
# as no. In THERE.
look_for() { # path
    if complaint="$(ls -d -- "$1" 2>&1)"; then
        THERE=yes
        return 0
    fi
    case "$complaint" in
    *": No such file or directory" | *": Not a directory") THERE=no ;;
    *) THERE=unknown ;;
    esac
}

# Looks for a path below an account's home, step by step. A link is followed only to what belongs to the account
# itself: root could read another account's files through it and tell them as this one's. Any other is 'foreign'.
look_below() { # home uid path-below
    below="$3"
    place="$1"
    look_for "$place"
    while [ "$THERE" = yes ] && [ -n "$below" ]; do
        place="$place/${below%%/*}"
        case "$below" in
        */*) below="${below#*/}" ;;
        *) below= ;;
        esac
        look_for "$place"
        if [ "$THERE" = yes ] && [ -L "$place" ] &&
            [ "$(stat -L -c %u -- "$place" 2>/dev/null || true)" != "$2" ]; then
            THERE=foreign
        fi
    done
}

# Whether a home holds a real folder with Porelo's data, settings or state, in HOLDS: yes, no, or unknown. A daemon
# that just started has made its state alone, and a taking off that broke off may have left only that.
look_for_porelo() { # home uid
    HOLDS=no
    for folder in .local/share/porelo .config/porelo .local/state/porelo; do
        look_below "$1" "$2" "$folder"
        if [ "$THERE" = unknown ]; then
            HOLDS=unknown
        elif [ "$THERE" = yes ] && [ -d "$place" ] && [ ! -L "$place" ]; then
            HOLDS=yes
            return 0
        fi
    done
}

# Whether a file below a home sets another place for the vault, names a further file that may, or cannot be read.
sets_other_place() { # home uid path-below
    look_below "$1" "$2" "$3"
    [ "$THERE" != no ] || return 1
    [ "$THERE" = yes ] && [ -f "$place" ] && [ -r "$place" ] || return 0
    none=0
    grep -Eq '^[^#]*(PORELO_VAULT|XDG_DATA_HOME|EnvironmentFile)=' "$place" 2>/dev/null || none=$?
    [ "$none" != 1 ]
}

# Whether an account's vault may lie elsewhere than by default. Only the files that usually set that are read.
vault_may_be_elsewhere() { # home uid
    if [ "$2" = "$(id -u)" ] &&
        { [ -n "${PORELO_VAULT:-}" ] || [ "${XDG_DATA_HOME:-$1/.local/share}" != "$1/.local/share" ]; }; then
        return 0
    fi
    for file in .profile .bash_profile .bash_login .bashrc .zshenv .zprofile .zshrc; do
        ! sets_other_place "$1" "$2" "$file" || return 0
    done
    for folder in .config/environment.d .config/systemd/user/porelod.service.d; do
        look_below "$1" "$2" "$folder"
        [ "$THERE" != no ] || continue
        [ "$THERE" = yes ] && [ -r "$place" ] && [ -x "$place" ] || return 0
        for file in "$place"/*.conf; do
            ! sets_other_place "$1" "$2" "$folder/${file##*/}" || return 0
        done
    done
    return 1
}

# Prints ',"vault":' and whether the account's vault file is there, and nothing where that cannot be told. The file is
# never opened. Another account's is told to root alone.
vault_member() { # home uid
    case "$(id -u)" in
    0 | "$2") ;;
    *) return 0 ;;
    esac
    ! vault_may_be_elsewhere "$1" "$2" || return 0
    look_below "$1" "$2" .local/share/porelo/vault.bin
    case "$THERE" in
    yes) [ ! -f "$place" ] || printf ',"vault":true' ;;
    no) printf ',"vault":false' ;;
    esac
}

# The accounts Porelo runs for, as a JSON array in ACCOUNTS: those of people, from uid 1000 on, that linger and whose
# home holds Porelo's data, settings or state. Fails where one of them cannot be judged: a list that lacks it would say
# that Porelo does not run for it.
read_accounts() {
    ACCOUNTS=
    HOME_OF_PORELO=
    look_for "$LINGER_DIRECTORY"
    case "$THERE" in
    no)
        ACCOUNTS='[]'
        return 0
        ;;
    unknown) return 1 ;;
    esac
    [ -r "$LINGER_DIRECTORY" ] && [ -x "$LINGER_DIRECTORY" ] || return 1
    for entry in "$LINGER_DIRECTORY"/*; do
        [ -e "$entry" ] || continue
        name="${entry##*/}"
        missing=0
        account="$(getent passwd "$name" 2>/dev/null)" || missing=$?
        # 2 is an account that is gone; its entry stays behind.
        [ "$missing" != 2 ] || continue
        [ "$missing" = 0 ] && [ "${account%%:*}" = "$name" ] || return 1
        uid="$(whole_number "$(printf '%s\n' "$account" | cut -d: -f3)")"
        home="$(printf '%s\n' "$account" | cut -d: -f6)"
        [ "${uid:-0}" -ge 1000 ] && [ "$uid" != 65534 ] || continue
        look_for_porelo "$home" "$uid"
        case "$HOLDS" in
        yes)
            HOME_OF_PORELO="${HOME_OF_PORELO:-$home}"
            ACCOUNTS="${ACCOUNTS:+$ACCOUNTS,}{\"name\":$(json_text "$name")$(vault_member "$home" "$uid")}"
            ;;
        unknown) return 1 ;;
        esac
    done
    ACCOUNTS="[$ACCOUNTS]"
}

# Prints the version of the installed package porelo; one removed but for its configuration is not installed.
porelo_version() {
    if [ "$FAMILY" = apt ]; then
        dpkg-query -W -f='${db:Status-Abbrev}|${Version}\n' porelo 2>/dev/null | sed -n 's/^.i [^|]*|//p'
    elif [ "$FAMILY" = dnf ]; then
        version="$(rpm -q --qf '%{VERSION}\n' porelo 2>/dev/null)" || return 0
        printf '%s\n' "$version" | sed -n 1p
    fi
}

# Prints the free bytes where the accounts' homes lie: the home of the account asked for, else of the first one
# Porelo runs for, else /home, else the root. Nothing where that one cannot be measured: another would mislead.
free_disk() {
    own="$(getent passwd "$USER_NAME" 2>/dev/null | cut -d: -f6 || true)"
    for folder in "$own" "$HOME_OF_PORELO" /home /; do
        [ -n "$folder" ] && [ -d "$folder" ] || continue
        free="$(df -Pk -- "$folder" 2>/dev/null |
            sed -n '2s/.* \([0-9][0-9]*\)  *[0-9][0-9]*% .*/\1/p' || true)"
        [ -z "$free" ] || printf '%s' "$((free * 1024))"
        return 0
    done
}

inspect_machine() {
    # Bytes rather than characters, and the messages 'look_for' knows.
    LC_ALL=C
    export LC_ALL

    answer="{\"v\":1,\"system\":{\"id\":$(json_text "$ID")"
    [ -z "${VERSION_ID:-}" ] || answer="$answer,\"version\":$(json_text "$VERSION_ID")"
    answer="$answer,\"name\":$(json_text "${PRETTY_NAME:-${NAME:-$ID}}")"
    answer="$answer,\"processor\":$(json_text "$(uname -m)")}"
    if [ "$FAMILY" = none ]; then
        answer="$answer,\"supported\":false"
    else
        answer="$answer,\"supported\":true"
    fi
    if [ -d "$SYSTEMD_RUNNING" ]; then
        answer="$answer,\"systemd\":true"
    else
        answer="$answer,\"systemd\":false"
    fi

    processors="$(whole_number "$(getconf _NPROCESSORS_ONLN 2>/dev/null || nproc 2>/dev/null || true)")"
    [ -z "$processors" ] || answer="$answer,\"processors\":$processors"
    memory="$(whole_number "$(sed -n 's/^MemTotal: *\([0-9]*\) kB$/\1/p' /proc/meminfo 2>/dev/null || true)")"
    [ -z "$memory" ] || answer="$answer,\"memory\":$((memory * 1024))"
    accounts_read=yes
    read_accounts || accounts_read=no
    free="$(free_disk)"
    [ -z "$free" ] || answer="$answer,\"freeDisk\":$free"

    version="$(porelo_version || true)"
    [ -z "$version" ] || answer="$answer,\"porelo\":{\"version\":$(json_text "$version")}"
    if [ "$accounts_read" = yes ]; then
        answer="$answer,\"accounts\":$ACCOUNTS"
    fi
    printf '%s}\n' "$answer" >&3
}
