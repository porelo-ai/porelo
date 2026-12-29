# shellcheck shell=sh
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

set_up_between_users() {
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
    fi

    if [ -d "$SPOOL/drop" ] && [ "$SPOOL_TAKEN" = no ] && [ "$ACCOUNT_WANTED" = yes ]; then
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
}
