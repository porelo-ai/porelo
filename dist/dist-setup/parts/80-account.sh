# shellcheck shell=sh
# The first range above every one that is held, by anybody, or nothing where the account holds one. A line
# that is not name, start and count is refused: what it holds cannot be told, and a range given twice lets
# one account's containers own another's files.
free_range() { # account uid-or-gid
    ids_held=/etc/sub$2
    [ -e "$ids_held" ] || ids_held=/dev/null
    # The accounts or groups themselves, whose own number may lie up there too, those of a directory included.
    case $2 in
    uid) ids_real=/etc/passwd ids_known=$(getent passwd) || return 1 ;;
    gid) ids_real=/etc/group ids_known=$(getent group) || return 1 ;;
    esac
    printf '%s\n' "$ids_known" | LC_ALL=C awk -F: -v name="$1" -v uid="$(id -u "$1" 2>/dev/null)" '
        FILENAME != ARGV[1] {
            if ($3 + 0 >= 100000) real[$3 + 0] = 1
            next
        }
        NF != 3 || $1 == "" || $2 !~ /^[0-9]+$/ || $3 !~ /^[0-9]+$/ || length($2) > 10 || length($3) > 10 ||
            $3 + 0 < 1 || $2 + $3 > 4294967295 { bad = NR; exit }
        $1 == name || (uid != "" && $1 == uid) { held = 1 }
        $2 + $3 > start { start = $2 + $3 }
        BEGIN { start = 100000 }
        END {
            if (bad) { print "line " bad " is no range" > "/dev/stderr"; exit 1 }
            if (held) exit 0
            do {
                moved = 0
                for (id in real) if (id + 0 >= start && id + 0 < start + 65536) { start = id + 1; moved = 1 }
            } while (moved)
            if (start + 65536 > 4294967295) { print "no free range is left" > "/dev/stderr"; exit 1 }
            printf "%.0f\n", start
        }' "$ids_held" "$ids_real" -
}

# Says whether the range stands there for this account and touches nobody else's: another program may have
# given one at the same moment.
range_is_alone() { # account file from
    LC_ALL=C awk -F: -v name="$1" -v from="$3" '
        $1 == name && $2 == from && $3 == 65536 { mine++; next }
        $2 + 0 < from + 65536 && from + 0 < $2 + $3 { other = 1 }
        END { exit !(mine == 1 && !other) }' "$2"
}

give_range() { # account uid-or-gid
    ids_file=/etc/sub$2
    from="$(free_range "$1" "$2")" || {
        echo "porelo-setup: $ids_file cannot be used; '$1' got no range of ids" >&2
        exit 5
    }
    if [ -z "$from" ]; then
        note "$1 holds a range in $ids_file already"
        return 0
    fi
    add_line "\"subids\",\"account\":\"$1\",\"ids\":\"$2\",\"from\":$from,\"count\":65536"
    run usermod "--add-sub${2}s" "$from-$((from + 65535))" "$1"
    if [ "$SHOW" != yes ] && ! range_is_alone "$1" "$ids_file" "$from"; then
        run usermod "--del-sub${2}s" "$from-$((from + 65535))" "$1" || true
        echo "porelo-setup: another program gave the range $from in $ids_file away at the same moment; run this again" >&2
        exit 5
    fi
    changed subids
}

# The first number from 1000 on that is above every account's and group's below 60000, as useradd itself
# chooses, and that no directory this machine asks for its accounts knows.
free_uid() {
    candidate=$(LC_ALL=C awk -F: '
        BEGIN { top = 999 }
        $3 ~ /^[0-9]+$/ && $3 + 0 < 60000 && $3 + 0 > top { top = $3 + 0 }
        END { print top + 1 }' /etc/passwd /etc/group) || return 1
    while getent passwd "$candidate" >/dev/null || getent group "$candidate" >/dev/null; do
        candidate=$((candidate + 1))
    done
    [ "$candidate" -lt 60000 ] || return 1
    echo "$candidate"
}

set_up_account() {
    say "the account tasks run as"
    if id -u "$USER_NAME" >/dev/null 2>&1; then
        note "$USER_NAME exists"
    else
        new_uid=$(free_uid) || {
            echo "porelo-setup: no uid is free for the account '$USER_NAME'" >&2
            exit 5
        }
        # With the uid, so that an account made anew under this name later is not taken for this one.
        account_line="\"account\",\"name\":\"$USER_NAME\",\"uid\":$new_uid"
        add_line "$account_line"
        # Without ranges of its own choice: they are given below, and recorded first.
        run useradd -m -u "$new_uid" -s /bin/bash -K SUB_UID_COUNT=0 -K SUB_GID_COUNT=0 "$USER_NAME" || {
            take_line_back "$account_line"
            echo "porelo-setup: the account '$USER_NAME' could not be made; what is wrong stands above" >&2
            exit 5
        }
        changed account
    fi

    # Without linger, systemd stops everything the user owns when their last session ends - including
    # conmon, so every task dies with exit 143 and its workspace is only reachable again by resuming.
    if [ "$(loginctl show-user "$USER_NAME" --property=Linger 2>/dev/null)" = "Linger=yes" ]; then
        note "linger is already enabled, so a task survives the session ending"
    else
        add_line "\"linger\",\"account\":\"$USER_NAME\""
        run loginctl enable-linger "$USER_NAME"
        changed linger
    fi

    # Rootless podman cannot map a container's users without these.
    give_range "$USER_NAME" uid
    give_range "$USER_NAME" gid
}
