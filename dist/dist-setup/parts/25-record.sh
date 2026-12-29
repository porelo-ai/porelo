# shellcheck shell=sh
# The record of what Porelo added to this machine, which taking off reads. porelo-host writes its own
# lines into it too; the form of a line, the lock and who may write are the contract's.
RECORD_DIR=/var/lib/porelo
RECORD=$RECORD_DIR/added.jsonl
RECORD_LOCK=$RECORD_DIR/added.lock
# Everything up to here has to be this owner's alone.
RECORD_TOP=/
RECORD_OWNER=0

record_refused() { # why
    echo "porelo-setup: $1, so what was added to this machine cannot be trusted; nothing was changed" >&2
    exit 5
}

# Refuses a path that is a link, that another account owns or that another account may write, and every
# directory above it: whoever can write one of them decides what is taken off as root later.
require_trusted() { # path
    trusted=$1
    while :; do
        [ ! -L "$trusted" ] || record_refused "$trusted is a link"
        trusted_as="$(LC_ALL=C stat -c '%u %A' "$trusted")" || record_refused "$trusted cannot be read"
        case "$trusted_as" in
        "$RECORD_OWNER "[-d]????-??-?) ;;
        *) record_refused "$trusted can be written by another account than root" ;;
        esac
        [ "$trusted" != "$RECORD_TOP" ] || break
        trusted=$(dirname "$trusted")
        [ "$trusted" != / ] || [ "$RECORD_TOP" = / ] || record_refused "$1 lies outside $RECORD_TOP"
    done
}

# One line in its one exact form, and no other: the shell has no parser of JSON, so a line that is not
# written like this is refused, never guessed at.
record_pattern() {
    text='"[A-Za-z0-9._+:@~/-]+"'
    number='(0|[1-9][0-9]{0,18})'
    printf '^\\{"v":1,"by":"(porelo-setup|porelo-host)","kind":('
    printf '"(package|group)","name":%s|' "$text"
    printf '"account","name":%s,"uid":%s|' "$text" "$number"
    printf '"source","path":%s|' "$text"
    printf '"linger","account":%s|' "$text"
    printf '"subids","account":%s,"ids":"(uid|gid)","from":%s,"count":%s|' "$text" "$number" "$number"
    printf '"firewall","path":%s,"unit":%s|' "$text" "$text"
    printf '"ssh","path":%s,"passwords":%s,"root":%s|' "$text" "$text" "$text"
    printf '"member","group":%s,"account":%s' "$text" "$text"
    printf ')\\}$'
}

check_record() {
    [ -e "$RECORD" ] || [ -L "$RECORD" ] || return 0
    require_trusted "$RECORD"
    [ -f "$RECORD" ] || record_refused "$RECORD is no file"
    [ -s "$RECORD" ] || return 0
    if [ "$(tail -c 1 "$RECORD" | od -An -tx1 | tr -d ' ')" != 0a ]; then
        record_refused "the last line of $RECORD is not whole"
    fi
    bad=0
    LC_ALL=C grep -a -n -v -E -e "$(record_pattern)" "$RECORD" >&2 || bad=$?
    case $bad in
    1) ;;
    0) record_refused "$RECORD holds the lines above in another form" ;;
    *) record_refused "$RECORD cannot be read" ;;
    esac
}

# Taken before the first change and held to the end of the run, on a descriptor that 'run' keeps from
# what it starts: a service a package starts would hold it for as long as it runs.
open_record() {
    [ "$SHOW" != yes ] || return 0
    [ -d "$RECORD_DIR" ] || [ -L "$RECORD_DIR" ] || (umask 022 && mkdir "$RECORD_DIR") ||
        record_refused "$RECORD_DIR cannot be made"
    require_trusted "$RECORD_DIR"
    [ -e "$RECORD_LOCK" ] || [ -L "$RECORD_LOCK" ] || (umask 077 && : >>"$RECORD_LOCK")
    require_trusted "$RECORD_LOCK"
    exec 8>>"$RECORD_LOCK"
    if ! flock -x -n 8; then
        note "waiting for another program that changes what Porelo added to this machine"
        flock -x -w 900 8 || {
            echo "porelo-setup: another change of this machine still runs; nothing was changed, try again later" >&2
            exit 75
        }
    fi
    check_record
    # Taking off may still end without a change, so it does this at its end.
    [ "$TAKE_OFF" = yes ] || drop_lines_without_their_thing
}

# What is there of all the record can name, each as its line says it, from the kind on.
things_there() {
    names_there=$(installed_names) || return 1
    printf '%s\n' "$names_there" | sed 's/.*/"package","name":"&"/' || return 1
    awk -F: '{ print "\"account\",\"name\":\"" $1 "\",\"uid\":" $3 }' /etc/passwd || return 1
    for ids in uid gid; do
        [ -e "/etc/sub$ids" ] || continue
        awk -F: -v ids="$ids" \
            '{ print "\"subids\",\"account\":\"" $1 "\",\"ids\":\"" ids "\",\"from\":" $2 ",\"count\":" $3 }' \
            "/etc/sub$ids" || return 1
    done
    for lingers in /var/lib/systemd/linger/*; do
        [ ! -e "$lingers" ] || printf '"linger","account":"%s"\n' "${lingers##*/}"
    done
    # Only the paths the record itself names are looked for.
    LC_ALL=C sed -n 's/.*"kind":"\([a-z]*\)","path":"\([^"]*\)".*/\1 \2/p' "$RECORD" |
        while read -r kind path; do
            if [ -e "$path" ] || { [ "$kind" = firewall ] && firewall_is_left; }; then
                printf '"%s","path":"%s"\n' "$kind" "$path"
            fi
        done
}

# A run that broke off between the line and its thing, or a thing somebody took away since, leaves a line
# that would later stand for whoever adds one of that name.
drop_lines_without_their_thing() {
    [ -s "$RECORD" ] || return 0
    kept="$RECORD.new"
    rm -f "$kept" "$kept.there"
    things_there >"$kept.there" || record_refused "what is on this machine cannot be listed"
    (umask 022 && LC_ALL=C awk -v packages="$([ "$TAKE_OFF" = no ] || echo 1)" '
        FILENAME == ARGV[1] { there[$0] = 1; next }
        # The packages of both writers are taken off here, so both their lines go.
        !index($0, "{\"v\":1,\"by\":\"porelo-setup\",") &&
            !(packages && index($0, "\"kind\":\"package\"")) { print; next }
        {
            thing = substr($0, index($0, "\"kind\":") + 7)
            sub(/}$/, "", thing)
            # What stood before SSH was changed, and the unit, say nothing about what is there.
            if (match(thing, /^"(firewall|ssh)","path":"[^"]*"/)) thing = substr(thing, 1, RLENGTH)
            if (thing in there) print
        }' "$kept.there" "$RECORD" >"$kept") || record_refused "$RECORD cannot be read"
    rm -f "$kept.there"
    if [ "$(cksum <"$kept")" = "$(cksum <"$RECORD")" ]; then
        rm -f "$kept"
    else
        sync "$kept"
        mv -f "$kept" "$RECORD"
    fi
}

# Takes a line of this script's own out again, when its thing could not be added: a name that stays in the
# record would later stand for whoever else adds a thing of that name. The other lines stay byte for byte.
take_line_back() { # the kind and its members, as JSON
    line='{"v":1,"by":"porelo-setup","kind":'"$1"'}'
    kept="$RECORD.new"
    rm -f "$kept"
    (umask 022 && LC_ALL=C grep -v -F -x -e "$line" "$RECORD" >"$kept") || [ $? = 1 ] || return 1
    sync "$kept" && mv -f "$kept" "$RECORD"
}

# Writes a line before its thing is added. One that stands already is not written again.
add_line() { # the kind and its members, as JSON
    line='{"v":1,"by":"porelo-setup","kind":'"$1"'}'
    printf '%s\n' "$line" | LC_ALL=C grep -q -E -e "$(record_pattern)" || {
        echo "porelo-setup: $1 has a character the record does not hold; stopped before adding it" >&2
        exit 5
    }
    if [ "$SHOW" = yes ]; then
        printf '   $ %s\n' "echo '$line' >> $RECORD"
        return 0
    fi
    if [ -f "$RECORD" ] && grep -q -F -x -e "$line" "$RECORD"; then
        return 0
    fi
    (umask 022 && printf '%s\n' "$line" >>"$RECORD") && sync "$RECORD" || {
        echo "porelo-setup: cannot write $RECORD; stopped before adding what the line names" >&2
        exit 5
    }
}
