# shellcheck shell=sh
# Takes Porelo off again. First one answer of everything this would do, made of the record, of what each
# account says of itself and of what porelo-host's own program says; then, unless something blocks, the
# doing, in an order in which a run that broke off can be run again.
# porelo-host set something up here where its folder is; its program alone may only have come with a package.
HOST_SETTINGS=/etc/porelo-host
HOST_ACCOUNTS=/var/lib/porelo-host/accounts
HOST_ENTRY=/usr/libexec/porelo-host/installation
PORELO_PROGRAM=/usr/bin/porelo
OWN_PLACE=/usr/share/porelo/setup/porelo-setup.sh
GVISOR_HELPER=/usr/share/porelo/setup/porelo-gvisor.sh
MOUNTS=/proc/self/mountinfo
OWN_CGROUP=/proc/self/cgroup
PROCESS_FOLDERS=/proc
RUNTIME_FOLDERS=/run/user

# How long an account or porelo-host may take to answer, and to take its part off.
ANSWER_WITHIN=300
TAKE_OFF_WITHIN=1800

# The folder with the lists of the answer, one entry on each line.
LISTS=

put() { # list entry
    grep -q -F -x -e "$2" "$LISTS/$1" || printf '%s\n' "$2" >>"$LISTS/$1"
}

taking_off_failed() { # why
    echo "porelo-setup: $1" >&2
    if [ "$TAKING" = yes ]; then
        echo "Porelo is only partly taken off; run this again once that is settled." >&2
        [ ! -s "$RECORD" ] || {
            echo "What was added and is still written down in $RECORD:" >&2
            sed 's/^/   /' "$RECORD" >&2
        }
    else
        echo "Nothing was changed." >&2
    fi
    exit 5
}
TAKING=no

in_record() { # the kind and its members, as JSON, by whoever wrote it
    [ -f "$RECORD" ] && LC_ALL=C grep -q -F -x -e '{"v":1,"by":"porelo-setup","kind":'"$1"'}' \
        -e '{"v":1,"by":"porelo-host","kind":'"$1"'}' "$RECORD"
}

recorded() { # kind member, whose values it prints
    [ -f "$RECORD" ] || return 0
    LC_ALL=C sed -n 's/.*"kind":"'"$1"'",.*"'"$2"'":"\{0,1\}\([^",}]*\).*/\1/p' "$RECORD" | sort -u
}

# A line of this script's own. Whoever added a thing undoes it: but for packages, what porelo-host wrote down is
# its own to take off.
in_own_lines() { # the kind and its members, as JSON
    [ -f "$RECORD" ] && LC_ALL=C grep -q -F -x -e '{"v":1,"by":"porelo-setup","kind":'"$1"'}' "$RECORD"
}

# Why a thing that is not this script's stays: porelo-host still uses what it added. Any other was there before,
# unless the machine was set up before anything was written down. Then nobody can say whose it is.
why_unlisted() { # how a line of porelo-host for it goes on after the kind's name
    if [ -n "${1:-}" ] && [ -f "$RECORD" ] &&
        LC_ALL=C grep -q -F -e '{"v":1,"by":"porelo-host","kind":'"$1" "$RECORD"; then
        echo used
        return 0
    fi
    if in_record '"package","name":"porelo"' || ! is_installed porelo; then
        echo before
    else
        echo unrecorded
    fi
}

passwd_field() { # account number-of-the-field
    getent passwd "$1" 2>/dev/null | cut -d: -f"$2"
}

# An account the script made is there: by its name and its uid, since one made anew is somebody else's.
is_made() { # account
    made_uid=$(passwd_field "$1" 3)
    [ -n "$made_uid" ] && in_own_lines "\"account\",\"name\":\"$1\",\"uid\":$made_uid"
}

# Whether an account's home is its alone, so that it can go with it. Another account in it or around it, or
# another file system mounted below it, would lose what this account does not own.
home_is_its_own() { # account
    mounted=
    own_uid=$(passwd_field "$1" 3)
    own_home=$(passwd_field "$1" 6)
    case "$own_home" in
    /?*/?*) ;;
    *) return 1 ;;
    esac
    [ -e "$own_home" ] || [ -L "$own_home" ] || return 0
    [ -d "$own_home" ] && [ ! -L "$own_home" ] || return 1
    [ "$(readlink -f -- "$own_home")" = "$own_home" ] || return 1
    [ "$(stat -c %u -- "$own_home")" = "$own_uid" ] || return 1
    # Kept first: a pipe would lose that the question failed, and every home would seem its account's alone.
    everybody=$(getent passwd) && printf '%s\n' "$everybody" | grep -q -e "^$(printf '%s' "$1" | sed 's/[.]/\\./g'):" ||
        return 1
    printf '%s\n' "$everybody" | LC_ALL=C awk -F: -v name="$1" -v uid="$own_uid" -v home="$own_home" '
        $1 == name { next }
        $3 == uid || $6 == home || index($6 "/", home "/") == 1 { shared = 1 }
        $6 != "" && $6 != "/" && index(home "/", $6 "/") == 1 { shared = 1 }
        END { exit shared }' || return 1
    mounted=$(awk -v home="$own_home" '$5 == home || index($5, home "/") == 1 { printf "%s%s", sep, $5; sep = " " }' "$MOUNTS") &&
        [ -z "$mounted" ]
}

# Runs Porelo as an account: only the installed program, with nothing of this environment, and without
# opening a session, so an account that is locked stays so. STARTED says whether it came to run at all.
as_account() { # seconds account argument...
    STARTED=no
    within=$1
    who=$2
    shift 2
    who_uid=$(passwd_field "$who" 3)
    # Without a session or lingering, as somebody locked is, podman has no folder to answer from, and nothing can
    # stop the daemon. It is lent for this one call; a question starts nothing of the account.
    lent=
    case "$*" in
    *--json) [ -d "$RUNTIME_FOLDERS/$who_uid" ] || lent=user-runtime-dir@$who_uid.service ;;
    *) [ -e "$RUNTIME_FOLDERS/$who_uid/bus" ] || lent=user@$who_uid.service ;;
    esac
    [ -z "$lent" ] || systemctl start "$lent" >&2 8>&- || return 1
    STARTED=yes
    answered=0
    timeout -k 30 "$within" runuser -u "$who" -- env -i -C / PATH=/usr/sbin:/usr/bin:/sbin:/bin LC_ALL=C.UTF-8 \
        "HOME=$(passwd_field "$who" 6)" "USER=$who" "LOGNAME=$who" "XDG_RUNTIME_DIR=/run/user/$who_uid" \
        "DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/$who_uid/bus" \
        "$PORELO_PROGRAM" "$@" </dev/null 3>&- 8>&- || answered=$?
    [ -z "$lent" ] || systemctl stop "$lent" >&2 8>&- || note "$lent cannot be stopped again"
    return "$answered"
}

# The one form of a part's answer. There is no parser of JSON here, so any other is no answer.
answer_pattern() {
    text='"[A-Za-z0-9._+:@~/-]+"'
    entry='\{"kind":"[a-z-]+"(,"[a-z]+":('"$text"'|0|[1-9][0-9]{0,17}))*\}'
    list="\\[($entry(,$entry)*)?\\]"
    printf '^\\{"v":1,"blocks":%s,"lost":%s,"goes":%s,"stays":%s,"undo":\\[("[a-z]+"(,"[a-z]+")*)?\\]\\}$' \
        "$list" "$list" "$list" "$list"
}

# Reads a part's answer into the folder given, a list in each file. Fails where it is no answer.
read_answer() { # file folder
    [ "$(wc -l <"$1")" -eq 1 ] && [ "$(tr -d '\n' <"$1" | wc -c)" -eq "$(($(wc -c <"$1") - 1))" ] || return 1
    LC_ALL=C grep -a -q -E -e "$(answer_pattern)" "$1" || return 1
    for list in blocks lost goes stays undo; do
        # No text holds a bracket, so a list ends at the first one.
        LC_ALL=C sed 's/.*"'"$list"'":\[\([^]]*\)\].*/\1/' "$1" |
            sed 's/},{/}\
{/g' | grep . >"$2/$list" || [ ! -s "$2/$list" ] || return 1
    done
}

ask_host() {
    mkdir "$LISTS/host"
    : >"$LISTS/host/undo"
    [ -e "$HOST_SETTINGS" ] || [ -L "$HOST_SETTINGS" ] || return 0
    HOST_THERE=yes
    note "asking porelo-host"
    if timeout -k 30 "$ANSWER_WITHIN" "$HOST_ENTRY" take-off --show </dev/null 3>&- 8>&- >"$LISTS/said" &&
        read_answer "$LISTS/said" "$LISTS/host"; then
        return 0
    fi
    note "porelo-host did not say what it holds; what is wrong stands above"
    rm -f "$LISTS/host"/*
    : >"$LISTS/host/undo"
    put blocks '{"kind":"unanswered","part":"porelo-host"}'
}

# An account speaks for itself alone: whether each entry names it once, and no other.
speaks_for() { # account folder
    for list in blocks lost goes stays; do
        [ -s "$2/$list" ] || continue
        LC_ALL=C awk -v own=",\"account\":\"$1\"" '
            { rest = $0; if (gsub(/,"account":/, "", rest) != 1 || !index($0, own)) wrong = 1 }
            END { exit wrong }' "$2/$list" || return 1
    done
}

# Asks an account what it would lose, what blocks, and what else goes or stays.
ask_account() { # account
    note "asking the account $1"
    mkdir "$LISTS/account"
    mounted=
    if [ -x "$PORELO_PROGRAM" ] && ! vault_may_be_elsewhere "$(passwd_field "$1" 6)" "$(passwd_field "$1" 3)" &&
        as_account "$ANSWER_WITHIN" "$1" setup --uninstall --json >"$LISTS/said" &&
        read_answer "$LISTS/said" "$LISTS/account" && speaks_for "$1" "$LISTS/account" &&
        { ! is_made "$1" || home_is_its_own "$1"; }; then
        for list in blocks lost goes stays; do cat "$LISTS/account/$list" >>"$LISTS/$list"; done
    else
        note "the account $1 did not say what it holds, or its home is not its alone"
        [ -z "$mounted" ] || note "mounted in it, and nothing is deleted across a mount: $mounted"
        note "a Porelo older than this script cannot say it; where that is so, update the package porelo first"
        put blocks "{\"kind\":\"unanswered\",\"part\":\"account:$1\"}"
    fi
    rm -rf "$LISTS/account"
}

# The accounts Porelo runs for or was made for, one on each line.
accounts_of_porelo() {
    read_accounts || return 1
    {
        printf '%s\n' "$ACCOUNTS" | sed 's/{"name":"/\
/g' | sed -n 's/^\([A-Za-z0-9._+@~-]*\)".*/\1/p'
        for made in $(recorded account name); do
            ! is_made "$made" || echo "$made"
        done
        # A run may have broken off after an account's half, with these still to go.
        for given in $(recorded linger account); do
            ! lingers_by_us "$given" || echo "$given"
        done
        for given in $(recorded subids account); do
            [ -z "$(ranges_of "$given")" ] || echo "$given"
        done
    } | LC_ALL=C sort -u
}

# The account the run came from, where that is a person's behind sudo.
calling_account() {
    case "${SUDO_UID:-0}" in
    0 | *[!0-9]*) ;;
    *) getent passwd "$SUDO_UID" | cut -d: -f1 ;;
    esac
}

# A session ends with its account, and everything started in it: the taking off itself, too.
runs_in_session_of() { # account
    grep -q -F "/user-$(passwd_field "$1" 3).slice" "$OWN_CGROUP"
}

# Of the packages given, those that can go: none that stays needs one of them, and the system does not
# protect it as one it cannot run without. Asked of the package
# manager's own trial run, again and again, since one that stays keeps those it needs.
removable() { # package...
    while [ $# -gt 0 ]; do
        if [ "$FAMILY" = apt ]; then
            trial=$(LC_ALL=C dpkg --simulate --purge "$@" 2>&1 8>&-) && break
            needed=$(printf '%s\n' "$trial" |
                sed -n 's/^dpkg: error processing package \([^ ]*\) .*/\1/p')
        else
            trial=$(LC_ALL=C rpm -e --test "$@" 2>&1 8>&-) && break
            needed=$(printf '%s\n' "$trial" |
                sed -n 's/^[[:space:]]*\([^ ].*\) is needed by (installed) .*/\1/p' | sed 's/ [<>=].*//' |
                while IFS= read -r capability; do
                    rpm -q --qf '%{NAME}\n' --whatprovides "$capability" 2>/dev/null || true
                done)
        fi
        left=
        for package in "$@"; do
            printf '%s\n' "$needed" | sed 's/:[a-z0-9]*$//' | grep -q -F -x -e "${package%:*}" || left="$left $package"
        done
        # shellcheck disable=SC2086
        set -- $left
        if [ -z "$needed" ] || [ "$(printf '%s' "$trial" | cksum)" = "${before:-}" ]; then
            printf '%s\n' "$trial" >&2
            return 1
        fi
        before=$(printf '%s' "$trial" | cksum)
    done
    [ $# -eq 0 ] || printf '%s\n' "$@"
}

lingers_by_us() { # account
    [ -e "$LINGER_DIRECTORY/$1" ] && in_own_lines "\"linger\",\"account\":\"$1\""
}

# Every package that is Porelo's to take away, in PACKAGES: those the record names, whoever wrote the line,
# and Porelo's own, which are certainly Porelo's.
choose_packages() { # whether the firewall goes, too
    all_installed=$(installed_names) && [ -n "$all_installed" ] ||
        taking_off_failed "what is installed cannot be listed"
    printf '%s\n' "$all_installed" | LC_ALL=C sort -u >"$LISTS/installed"
    {
        recorded package name
        grep -E '^porelo(-[a-z0-9-]+)?$' "$LISTS/installed" || true
    } | LC_ALL=C sort -u | LC_ALL=C comm -12 - "$LISTS/installed" >"$LISTS/candidates"
    # What porelo-host says stays is left to it.
    for package in $(cat "$LISTS/candidates"); do
        [ -s "$LISTS/host/stays" ] &&
            grep -q -F -e "{\"kind\":\"package\",\"name\":\"$package\"," "$LISTS/host/stays" || echo "$package"
    done >"$LISTS/without"
    mv "$LISTS/without" "$LISTS/candidates"
    cp "$LISTS/candidates" "$LISTS/may-go"
    # A firewall that stays keeps the program that loads it.
    if [ "$1" = no ] && [ -n "$(recorded firewall path)" ]; then
        grep -v -x nftables "$LISTS/candidates" >"$LISTS/may-go" || true
    fi
    # shellcheck disable=SC2046
    PACKAGES=$(removable $(cat "$LISTS/may-go")) ||
        taking_off_failed "the package manager does not say which packages can go; what it said stands above"
}

is_asked() { # firewall-or-ssh
    case " $UNDO " in
    *" $1 "*) return 0 ;;
    esac
    return 1
}

# What stands before the taking off, in ANSWER.
make_answer() {
    rm -rf "${LISTS:?}"/*
    KEEPS_CLOSED=
    for list in blocks lost goes stays undo; do : >"$LISTS/$list"; done
    HOST_THERE=no
    ask_host
    ALL_ACCOUNTS=$(accounts_of_porelo) || taking_off_failed "the accounts Porelo runs for cannot be read"
    if [ -n "$ONLY_ACCOUNT" ]; then
        TAKEN=$ONLY_ACCOUNT
        # Of porelo-host only what holds this one account back counts.
        if [ -s "$LISTS/host/blocks" ]; then
            grep -F -e "\"account\":\"$ONLY_ACCOUNT\"" "$LISTS/host/blocks" >>"$LISTS/blocks" || true
        fi
    else
        TAKEN=$ALL_ACCOUNTS
        for list in blocks lost goes stays; do
            [ ! -s "$LISTS/host/$list" ] || cat "$LISTS/host/$list" >>"$LISTS/$list"
        done
        name_other_users
    fi
    for account in $TAKEN; do
        ask_account "$account"
        name_account "$account"
    done
    name_shared
    say_once <"$LISTS/stays" >"$LISTS/once" && mv "$LISTS/once" "$LISTS/stays"
    ANSWER='{"v":1'
    for list in blocks lost goes stays undo; do
        ANSWER="$ANSWER,\"$list\":[$(awk '!seen[$0]++' "$LISTS/$list" | paste -s -d , -)]"
    done
    ANSWER="$ANSWER}"
}

# Two parts may name the same thing that stays: one line then, with the reason of the part that knows one.
say_once() {
    awk '{
        thing = $0
        sub(/,"why":"[a-z]+"/, "", thing)
        if (!(thing in line)) order[++count] = thing
        if (!(thing in line) || line[thing] ~ /"why":"unrecorded"/) line[thing] = $0
    } END { for (each = 1; each <= count; each++) print line[order[each]] }'
}

# Those porelo-host takes off itself are no other users of this machine: the people of a server go with it.
name_other_users() {
    caller=$(calling_account)
    people=
    for account in $ALL_ACCOUNTS; do
        ! goes_with_host "$account" || continue
        ! grep -s -q -F -x -e "{\"kind\":\"account\",\"name\":\"$account\"}" "$LISTS/host/lost" || continue
        people="$people $account"
    done
    # shellcheck disable=SC2086
    set -- $people
    # The only one there is is the one Porelo is taken off for, whoever calls.
    [ $# -gt 1 ] || return 0
    for account in "$@"; do
        [ "$account" = "$caller" ] || put blocks "{\"kind\":\"used\",\"account\":\"$account\"}"
    done
}

# Whether porelo-host takes the account off itself, and with it what it was given: one it made, by the uid it
# wrote down, that its answer does not say stays.
goes_with_host() { # account
    [ -z "$ONLY_ACCOUNT" ] && [ "$HOST_THERE" = yes ] && [ -f "$HOST_ACCOUNTS/$1" ] &&
        [ "$(cat "$HOST_ACCOUNTS/$1")" = "$(passwd_field "$1" 3)" ] &&
        ! grep -s -q -F -e "{\"kind\":\"account\",\"name\":\"$1\"," "$LISTS/host/stays"
}

name_account() { # account
    if is_made "$1"; then
        put lost "{\"kind\":\"account\",\"name\":\"$1\"}"
        ! runs_in_session_of "$1" || put blocks "{\"kind\":\"session\",\"account\":\"$1\"}"
    elif [ -n "$ONLY_ACCOUNT" ] && in_record "\"account\",\"name\":\"$1\",\"uid\":$(passwd_field "$1" 3)"; then
        # porelo-host made it, and takes it off with the rest of its own.
        put stays "{\"kind\":\"account\",\"name\":\"$1\",\"why\":\"used\"}"
    fi
    # Podman's own folder: whether Porelo or the person had it made first is written nowhere.
    if ! is_made "$1" && ! goes_with_host "$1" && [ -d "$(passwd_field "$1" 6)/.local/share/containers" ]; then
        put stays "{\"kind\":\"containers\",\"account\":\"$1\",\"why\":\"unrecorded\"}"
    fi
    if [ -e "$LINGER_DIRECTORY/$1" ]; then
        if lingers_by_us "$1"; then
            put goes "{\"kind\":\"linger\",\"account\":\"$1\"}"
        elif ! goes_with_host "$1"; then
            put stays "{\"kind\":\"linger\",\"account\":\"$1\",\"why\":\"$(why_unlisted "\"linger\",\"account\":\"$1\"")\"}"
        fi
    fi
    if [ -n "$(ranges_of "$1")" ]; then
        put goes "{\"kind\":\"subids\",\"account\":\"$1\"}"
    elif ! goes_with_host "$1" && grep -q -F -e "$1:" /etc/subuid /etc/subgid 2>/dev/null; then
        put stays "{\"kind\":\"subids\",\"account\":\"$1\",\"why\":\"$(why_unlisted "\"subids\",\"account\":\"$1\",")\"}"
    fi
}

# The recorded ranges of an account that still stand as they were given, as 'uid from count'.
ranges_of() { # account
    [ -f "$RECORD" ] || return 0
    LC_ALL=C sed -n 's/^{"v":1,"by":"porelo-setup","kind":"subids","account":"\([^"]*\)","ids":"\([a-z]*\)","from":\([0-9]*\),"count":\([0-9]*\)}$/\1 \2 \3 \4/p' "$RECORD" |
        while read -r whose ids from count; do
            [ "$whose" = "$1" ] || continue
            ! grep -q -F -x -e "$1:$from:$count" "/etc/sub$ids" || echo "$ids $from $count"
        done
}

name_shared() {
    if [ -n "$ONLY_ACCOUNT" ]; then
        put stays '{"kind":"package","name":"porelo","why":"used"}'
        put stays '{"kind":"source","why":"used"}'
        return 0
    fi
    # As without --undo, which changes nothing in the answer.
    choose_packages no
    for package in $PACKAGES; do
        put goes "{\"kind\":\"package\",\"name\":\"$package\"}"
    done
    for package in $(cat "$LISTS/candidates"); do
        printf '%s\n' "$PACKAGES" | grep -q -F -x -e "$package" ||
            put stays "{\"kind\":\"package\",\"name\":\"$package\",\"why\":\"used\"}"
    done
    why=$(why_unlisted)
    # Those the script itself asks for; what else is on the machine is none of its business.
    for package in $BASE_PACKAGES; do
        if grep -q -F -x -e "$package" "$LISTS/installed" && ! grep -q -F -x -e "$package" "$LISTS/candidates"; then
            put stays "{\"kind\":\"package\",\"name\":\"$package\",\"why\":\"$why\"}"
        fi
    done
    for file in $(source_files); do
        if source_is_porelos "$file"; then
            put goes '{"kind":"source"}'
        else
            put stays "{\"kind\":\"source\",\"why\":\"$why\"}"
        fi
    done
    if [ "$HOST_THERE" = no ] && gvisor_is_there; then
        put goes '{"kind":"feature","name":"gvisor"}'
    fi
    for what in firewall ssh; do
        if grep -q -F -e "\"$what\"" "$LISTS/host/undo" || can_undo "$what"; then
            put undo "\"$what\""
        fi
    done
}

# The files of the package source that are there, of this system's package manager alone.
source_files() {
    case $FAMILY in
    apt) set -- /etc/apt/sources.list.d/porelo.list /usr/share/keyrings/porelo.gpg ;;
    *) set -- /etc/yum.repos.d/porelo.repo ;;
    esac
    for file in "$@"; do
        [ ! -e "$file" ] || echo "$file"
    done
}

# Whether a file of the package source is Porelo's for certain: by its line, or by what it says. The name alone
# says nothing.
source_is_porelos() { # file
    ! in_own_lines "\"source\",\"path\":\"$1\"" || return 0
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    case "$1" in
    *.gpg)
        # A folder of its own, so root's ~/.gnupg is neither made nor touched.
        [ -d "$LISTS/keys" ] || mkdir -m 700 "$LISTS/keys"
        says=$(gpg --homedir "$LISTS/keys" --show-keys --with-colons "$1" 2>/dev/null) || return 1
        [ "$(printf '%s\n' "$says" | sed -n 's/^fpr:*\([0-9A-F]*\):$/\1/p' | sed 1q)" = "$KEY_FINGERPRINT" ] &&
            [ "$(printf '%s\n' "$says" | grep -c '^pub:')" = 1 ]
        ;;
    *.list) ! grep -v -F -e " $BASE/porelo-dist-deb " "$1" | grep -q '[^[:space:]]' ;;
    *)
        [ "$(grep -c '^\[' "$1")" = 1 ] && grep -q -x '\[porelo\]' "$1" &&
            grep -q -F -e "baseurl=$BASE/porelo-dist-rpm/" "$1"
        ;;
    esac
}

gvisor_is_there() {
    [ -f "$GVISOR_HELPER" ] || return 1
    said=$(sh "$GVISOR_HELPER" status --json 3>&- 8>&- 2>/dev/null) || said=
    case "$said" in
    '{"v":1,"state":"absent"'*) return 1 ;;
    '{"v":1,"state":"'*) return 0 ;;
    esac
    taking_off_failed "gVisor's own script does not say whether it is installed"
}

# Whether this script closed it, and it can be opened again without locking everybody out.
can_undo() { # firewall-or-ssh
    case $1 in
    ssh) [ -n "$(recorded_by_script ssh)" ] && every_staying_account_has_a_key ;;
    *) [ -n "$(recorded_by_script "$1")" ] ;;
    esac
}

recorded_by_script() { # kind
    [ ! -f "$RECORD" ] || grep -F -e "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":\"$1\"," "$RECORD" || true
}

# Reads the record for an answer alone: nothing is made, not even the lock's file.
read_record_alone() {
    [ -e "$RECORD_DIR" ] || [ -L "$RECORD_DIR" ] || return 0
    require_trusted "$RECORD_DIR"
    if [ -e "$RECORD_LOCK" ]; then
        require_trusted "$RECORD_LOCK"
        exec 8<"$RECORD_LOCK"
        flock -s -w 900 8 || {
            echo "porelo-setup: another change of this machine still runs; try again later" >&2
            exit 75
        }
    fi
    check_record
}

take_off() {
    choose_package_manager
    LISTS=$(mktemp -d /run/porelo-setup.XXXXXX)
    REMOVING=no
    trap 'put_script_back; rm -rf "$LISTS"' 0
    # A shell that a signal ends leaves without the line above: so it ends itself.
    trap 'exit 129' HUP
    trap 'exit 130' INT
    trap 'exit 141' PIPE
    trap 'exit 143' TERM
    if [ -n "$ONLY_ACCOUNT" ] && [ -z "$(passwd_field "$ONLY_ACCOUNT" 3)" ]; then
        echo "porelo-setup: there is no account '$ONLY_ACCOUNT' here" >&2
        exit 2
    fi
    if [ "$SHOW" = yes ]; then
        read_record_alone
    else
        open_record
    fi
    say "what stands before taking Porelo off"
    make_answer
    if [ "$SHOW" = yes ]; then
        printf '%s\n' "$ANSWER" >&3
        return 0
    fi
    if [ -s "$LISTS/blocks" ]; then
        printf '%s\n' "$ANSWER" >&3
        echo "porelo-setup: something above blocks taking Porelo off; nothing was changed" >&2
        exit 7
    fi
    if [ -n "$SHOWN" ] && [ "$(printf '%s' "$ANSWER" | sha256sum | cut -d' ' -f1)" != "$SHOWN" ]; then
        printf '%s\n' "$ANSWER" >&3
        echo "porelo-setup: this is no longer what was shown; nothing was changed" >&2
        exit 8
    fi
    for what in $UNDO; do
        grep -q -F -x -e "\"$what\"" "$LISTS/undo" ||
            taking_off_failed "'$what' cannot be undone now$([ "$what" != ssh ] || printf '%s' "${KEEPS_CLOSED:+; $KEEPS_CLOSED}")"
    done
    if [ -z "$ONLY_ACCOUNT" ]; then
        # What was shown is all that goes, also where more could go later; undoing the firewall lets its program go.
        ! is_asked firewall || choose_packages yes
        AGREED=$PACKAGES
        take_off_host
    fi
    for account in $TAKEN; do take_off_account "$account"; done
    for account in $TAKEN; do take_off_its_things "$account"; done
    [ -n "$ONLY_ACCOUNT" ] || take_off_shared
    drop_lines_without_their_thing
    # The lock's file stays: two runs could each hold a lock of their own otherwise.
    [ -s "$RECORD" ] || rm -f "$RECORD"
    say "taken off"
    printf '%s\n' "$ANSWER" >&3
}

take_off_host() {
    [ "$HOST_THERE" = yes ] || return 0
    say "what porelo-host set up"
    set --
    for what in $UNDO; do
        ! grep -q -F -e "\"$what\"" "$LISTS/host/undo" || set -- "$@" --undo "$what"
    done
    ended=0
    run timeout -k 30 "$TAKE_OFF_WITHIN" "$HOST_ENTRY" take-off "$@" </dev/null 3>&- || ended=$?
    case $ended in
    0) TAKING=yes ;;
    7 | 75)
        echo "porelo-setup: porelo-host changed nothing, and so did this; what holds it back stands above" >&2
        exit "$ended"
        ;;
    *)
        TAKING=yes
        taking_off_failed "porelo-host's part ended with $ended"
        ;;
    esac
    # It took its own lines out.
    check_record
}

# Whether an account's login has expired, by the day the system keeps for it, counted from 1970.
login_expired() { # account
    last_day=$(getent shadow "$1" 2>/dev/null | cut -d: -f8)
    case "$last_day" in
    '' | *[!0-9]*) return 1 ;;
    esac
    [ "$last_day" -le "$(($(date +%s) / 86400))" ]
}

take_off_account() { # account
    # porelo-host may have taken it away, or a run before this one.
    [ -n "$(passwd_field "$1" 3)" ] || return 0
    say "Porelo in the account $1"
    ended=0
    as_account "$TAKE_OFF_WITHIN" "$1" setup --uninstall || ended=$?
    if [ "$ended" = 7 ] && [ "$TAKING" = no ]; then
        echo "porelo-setup: something came up in the account $1 that blocks; nothing was changed" >&2
        exit 7
    fi
    if [ "$STARTED" = no ]; then
        ! login_expired "$1" ||
            taking_off_failed "nothing can be started for the account $1, whose login has expired; what is wrong stands above"
        taking_off_failed "nothing can be started for the account $1; what is wrong stands above"
    fi
    TAKING=yes
    [ "$ended" = 0 ] || taking_off_failed "the account $1 ended with $ended"
    # Looked at and not believed: a Porelo older than this script ends well and leaves the vault.
    left=$(left_of_porelo "$(passwd_field "$1" 6)")
    [ -z "$left" ] || taking_off_failed "the account $1 said it is done, but these are still there: $left"
}

# What of Porelo's own is still in a home, by its paths.
left_of_porelo() { # home
    for own in .local/share/porelo .local/state/porelo .config/porelo \
        .config/systemd/user/default.target.wants/porelod.service; do
        if [ -e "$1/$own" ] || [ -L "$1/$own" ]; then echo "$1/$own"; fi
    done | paste -s -d ' ' -
}

# The package takes this script away before the packages it needs, so one of those that fails would leave nothing to
# run again: the script is put back then, and goes with the run that gets through.
put_script_back() {
    [ "$REMOVING" = yes ] && [ -s "$LISTS/script" ] && [ ! -e "$OWN_PLACE" ] || return 0
    mkdir -p "${OWN_PLACE%/*}" && cp "$LISTS/script" "$OWN_PLACE" && chmod 755 "$OWN_PLACE" ||
        echo "porelo-setup: this script could not be put back at $OWN_PLACE" >&2
}

take_put_back_script() {
    ! installed_names | grep -q -x porelo || return 0
    [ ! -e "$OWN_PLACE" ] || run rm -f "$OWN_PLACE" || taking_off_failed "$OWN_PLACE cannot be removed"
    rmdir "${OWN_PLACE%/*}" "${OWN_PLACE%/*/*}" 2>/dev/null || true
}

take_off_its_things() { # account
    [ -n "$(passwd_field "$1" 3)" ] || return 0
    if lingers_by_us "$1"; then
        run loginctl disable-linger "$1" || taking_off_failed "linger of $1 cannot be switched off"
    fi
    if is_made "$1"; then
        remove_account "$1"
        return 0
    fi
    ranges_of "$1" >"$LISTS/ranges"
    while read -r ids from count; do
        run usermod "--del-sub${ids}s" "$from-$((from + count - 1))" "$1" ||
            taking_off_failed "the range $from of $1 cannot be taken back"
    done <"$LISTS/ranges"
}

remove_account() { # account
    say "the account $1"
    gone_uid=$(passwd_field "$1" 3)
    run loginctl terminate-user "$1" 2>/dev/null || true
    run systemctl stop "user@$gone_uid.service" || true
    wait_for_its_processes || {
        # By its slice first, since a number may be another account's process by now.
        run systemctl kill --signal=KILL "user-$gone_uid.slice" || true
        wait_for_its_processes || end_its_processes "$1" ||
            taking_off_failed "processes of $1 still run; the account stays"
    }
    # Asked again: the answer is a while old by now, and what follows cannot be taken back.
    is_made "$1" && home_is_its_own "$1" ||
        taking_off_failed "the home of $1 is no longer its alone${mounted:+, this is mounted there: $mounted}; the account stays"
    # The home before its account: userdel deletes the account first, and nothing would name a home it leaves. Links go
    # as links, and what was mounted since the look above is not entered.
    run rm -rf --one-file-system -- "${own_home:?}" && [ ! -e "$own_home" ] ||
        taking_off_failed "$own_home cannot be removed; the account $1 stays until it can"
    # On some systems it fails for the home it does not find, though the account is gone.
    run userdel --remove "$1" || [ -z "$(passwd_field "$1" 3)" ] ||
        taking_off_failed "the account $1 cannot be removed"
}

# Ends what runs outside the account's slice: podman leaves a process of the account in the session of whoever had it
# asked. Only for an account this script made, by the numbers read right before, ten times at most.
end_its_processes() { # account
    is_made "$1" && [ "$(passwd_field "$1" 3)" = "$gone_uid" ] && [ "$gone_uid" -ge 1000 ] || return 1
    looks=0
    while [ "$looks" -lt 10 ]; do
        numbers=$(processes_of "$gone_uid")
        [ -n "$numbers" ] || break
        # shellcheck disable=SC2086
        run kill -KILL $numbers || true
        sleep 1
        looks=$((looks + 1))
    done
    [ "$(process_runs "$gone_uid")" = no ]
}

# The numbers of the processes a uid started, on one line.
processes_of() { # uid
    cat "$PROCESS_FOLDERS"/[0-9]*/status 2>/dev/null | awk -v uid="$1" '
        $1 == "Name:" { number = ""; ended = 0 }
        $1 == "State:" { ended = ($2 == "Z") }
        $1 == "Pid:" { number = $2 }
        $1 == "Uid:" && $2 == uid && !ended && number > 1 { printf "%s%s", sep, number; sep = " " }'
}

# Says whether a process of a uid still runs: yes, no, or nothing where none can be read. Read from the kernel, since
# a small system has no pgrep. One that ended and is only not yet collected holds nothing any more.
process_runs() { # uid
    cat "$PROCESS_FOLDERS"/[0-9]*/status 2>/dev/null | awk -v uid="$1" '
        $1 == "State:" { ended = ($2 == "Z") }
        $1 == "Uid:" { seen = 1; if (!ended && ($2 == uid || $3 == uid || $4 == uid)) runs = 1 }
        END { if (seen) print runs ? "yes" : "no" }'
}

# Waits for the processes of the account that goes to end, half a minute at most.
wait_for_its_processes() {
    waited=0
    while :; do
        running=$(process_runs "$gone_uid")
        [ -n "$running" ] || taking_off_failed "the processes of the uid $gone_uid cannot be listed"
        [ "$running" = yes ] || return 0
        [ "$waited" -lt 30 ] || return 1
        sleep 1
        waited=$((waited + 1))
    done
}

take_off_shared() {
    for what in $UNDO; do
        [ -z "$(recorded_by_script "$what")" ] || undo_closing "$what"
    done
    if [ "$HOST_THERE" = no ] && gvisor_is_there; then
        say "gVisor"
        run sh "$GVISOR_HELPER" remove 3>&- || taking_off_failed "gVisor cannot be removed"
        TAKING=yes
    fi
    say "the package source"
    for file in $(source_files); do
        source_is_porelos "$file" || continue
        TAKING=yes
        run rm -f "$file" || taking_off_failed "$file cannot be removed"
    done
    say "the packages"
    # Asked again: porelo-host's part is gone now, and with it what needed some of them.
    choose_packages "$(is_asked firewall && echo yes || echo no)"
    PACKAGES=$(for package in $PACKAGES; do
        ! printf '%s\n' "$AGREED" | grep -q -F -x -e "$package" || echo "$package"
    done)
    if [ -n "$PACKAGES" ]; then
        TAKING=yes
        [ ! -f "$OWN_PLACE" ] || cp "$OWN_PLACE" "$LISTS/script"
        REMOVING=yes
        # shellcheck disable=SC2086
        if [ "$FAMILY" = apt ]; then
            run apt-get -o DPkg::Lock::Timeout=300 -o APT::Get::AutomaticRemove=false purge -y -qq $PACKAGES
        else
            run dnf remove -y -q --setopt=clean_requirements_on_remove=False $PACKAGES
        fi || taking_off_failed "the packages cannot be removed"
        REMOVING=no
    fi
    take_put_back_script
}
