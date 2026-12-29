# shellcheck shell=sh
# Closes a server of one's own: only keys log in, and other machines reach nothing but SSH. Done only with
# --close-server. Whatever could lock the person out, or leave open what is told as closed, is looked for
# before the first change; what cannot be told for certain is refused.
SSHD=/usr/sbin/sshd
SSHD_FOLDER=/etc/ssh/sshd_config.d
# Before all others in the folder, since sshd takes the first value it reads.
SSH_FILE=$SSHD_FOLDER/00-porelo.conf
# There while sshd may not have read the file as it stands; gone after a restart, as is the need for it.
SSH_UNREAD=/run/porelo-setup.sshd-unread
FIREWALL_FILE=/etc/porelo/firewall.nft
FIREWALL_UNIT=porelo-firewall.service
FIREWALL_UNIT_FILE=/etc/systemd/system/$FIREWALL_UNIT
# nftables.service empties every table when it starts, reloads or stops.
NFTABLES_FILE=/etc/systemd/system/nftables.service.d/porelo-firewall.conf
FIREWALL_TABLE=porelo_firewall
PROCESSES=/proc
NETWORKS=/sys/class/net

closing_refused() { # why
    echo "porelo-setup: $1" >&2
    echo "The server was not closed, and nothing of its SSH and its firewall was changed." >&2
    exit 5
}

# What the run came through, as SSH tells it: 'address port address port', and nothing at a console. sudo
# takes it out of the environment, so the programs this one was started by are asked too.
connection() {
    if [ -n "${SSH_CONNECTION:-}" ]; then
        printf '%s\n' "$SSH_CONNECTION"
        return 0
    fi
    asked=$$
    while [ "$asked" -gt 1 ]; do
        came="$(tr '\0' '\n' 2>/dev/null <"$PROCESSES/$asked/environ" | sed -n 's/^SSH_CONNECTION=//p' | sed 1q)"
        if [ -n "$came" ]; then
            printf '%s\n' "$came"
            return 0
        fi
        asked="$(sed 's/.*) [^ ]* \([0-9]*\) .*/\1/' "$PROCESSES/$asked/stat" 2>/dev/null)"
        [ -n "$asked" ] || return 0
    done
}

# Finds the running sshd: its unit, its process, the options it was started with, and the socket systemd
# listens on for it. Fails where neither a service nor a socket of it is active.
find_sshd() {
    SSH_UNIT='' SSH_PROCESS=0 SSH_OPTIONS='' SSH_SOCKET=''
    for unit in ssh sshd; do
        [ -n "$SSH_UNIT" ] || ! systemctl -q is-active "$unit.service" || SSH_UNIT=$unit.service
        [ -n "$SSH_SOCKET" ] || ! systemctl -q is-active "$unit.socket" || SSH_SOCKET=$unit.socket
    done
    if [ -n "$SSH_UNIT" ]; then
        SSH_PROCESS="$(systemctl show -p MainPID --value "$SSH_UNIT")"
        [ "${SSH_PROCESS:-0}" -gt 0 ] || return 1
        # sshd names itself 'sshd: /usr/sbin/sshd -D -p 2222 [listener] 0 of 10-100 startups'.
        title="$(tr '\0' ' ' <"$PROCESSES/$SSH_PROCESS/cmdline")"
        case "$title" in
        "sshd: $SSHD "*" [listener]"*) ;;
        *) return 1 ;;
        esac
        title="${title#"sshd: $SSHD"}"
        # Not in the foreground here: it only says its settings.
        SSH_OPTIONS="$(printf '%s' "${title%%" [listener]"*} " | sed 's/ -D / /g')"
    elif [ -n "$SSH_SOCKET" ]; then
        # Nobody is logged in through it, so no process shows how sshd would be started: only the way these
        # systems ship it is taken.
        started="$(systemctl show -p Environment -p EnvironmentFiles -p ExecStart "${SSH_SOCKET%.socket}.service")"
        [ "$(systemctl show -p Accept --value "$SSH_SOCKET")" = no ] || return 1
        # shellcheck disable=SC2016
        [ "$(printf '%s\n' "$started" | sed -n 's/^ExecStart=.* argv\[\]=\(.*\) ; ignore_errors=.*/\1/p' |
            sed 's/ \$\(SSHD_OPTS\|OPTIONS\)$//')" = "$SSHD -D" ] || return 1
        ! printf '%s\n' "$started" | grep -q '^Environment=\(.* \)\{0,1\}"\{0,1\}\(SSHD_OPTS\|OPTIONS\)=[^ ]' || return 1
        ! printf '%s\n' "$started" | grep '^EnvironmentFiles=' |
            grep -qv '^EnvironmentFiles=\(/etc/default/ssh\|/etc/sysconfig/sshd\) (' || return 1
        ! grep -Eqs '^[[:space:]]*(SSHD_OPTS|OPTIONS)=.*[A-Za-z]' /etc/default/ssh /etc/sysconfig/sshd || return 1
    else
        return 1
    fi
}

# Asks sshd itself what its settings come to: as they are, or as they would be without this script's file or
# with a new one. The folder is only another one for that one process; nothing on the machine changes.
sshd_says() { # as-it-is|open|closed sshd-option...
    (
        how="$1"
        shift
        other=
        if [ "$how" != as-it-is ] && [ -d "$SSHD_FOLDER" ]; then
            other="$(mktemp -d /run/porelo-closing.XXXXXX)" || exit 1
            trap 'rm -rf "$other"' 0
            cp -a "$SSHD_FOLDER/." "$other/" || exit 1
            rm -f "$other/${SSH_FILE##*/}"
            [ "$how" = open ] || ssh_settings >"$other/${SSH_FILE##*/}" || exit 1
        fi
        # Debian's sshd wants its empty folder, which is only there while the service runs.
        # shellcheck disable=SC2016,SC2086
        unshare -m sh -c '
            [ -z "$1" ] || mount --bind "$1" "$2" || exit 1
            [ -d /run/sshd ] || { mount -t tmpfs tmpfs /run && mkdir -m 755 /run/sshd; } || exit 1
            shift 2
            exec "$@"' sh "$other" "$SSHD_FOLDER" "$SSHD" $SSH_OPTIONS "$@" 3>&- 8>&-
    )
}

# The settings that hold for a login of this account from where the run came from.
settings_of() { # open|closed account
    sshd_says "$1" -T -C "user=$2,host=$FROM_ADDRESS,addr=$FROM_ADDRESS,laddr=$TO_ADDRESS,lport=$TO_PORT"
}

read_connection() {
    # shellcheck disable=SC2046
    set -- $(connection)
    CONNECTED=no
    # An address nobody has, where the run came through no connection.
    FROM_ADDRESS=192.0.2.1 TO_ADDRESS=192.0.2.2 TO_PORT=22
    if [ $# -eq 4 ]; then
        CONNECTED=yes FROM_ADDRESS=$1 TO_ADDRESS=$3 TO_PORT=$4
    fi
}

# Refuses where the run came through a tunnel that ends on this server: the tunnel's own port closes, and with it
# the way back in. Told by the network the answers to that login leave through.
refuse_tunnel() {
    [ "$CONNECTED" = yes ] || return 0
    case "$FROM_ADDRESS" in
    *%*) way="${FROM_ADDRESS#*%}" ;;
    *) way="$(ip -o route get "$FROM_ADDRESS" from "$TO_ADDRESS" 2>/dev/null |
        sed -n 's/.* dev \([^ ]*\).*/\1/p' | sed 1q)" ;;
    esac
    kind="$(cat "$NETWORKS/${way:-.}/type" 2>/dev/null)" ||
        closing_refused "it cannot be told through which network you came in from $FROM_ADDRESS"
    # Point-to-point, IP in IP, GRE, and what has no hardware of its own, as WireGuard's and a VPN program's.
    case "$kind" in
    512 | 768 | 769 | 776 | 778 | 823 | 65534) ;;
    *) [ -e "$NETWORKS/$way/tun_flags" ] || return 0 ;;
    esac
    closing_refused "you came in through '$way', a tunnel that ends on this server; closed, it would let nobody in any more, you included. Log in through the server's own address and run this again"
}

# A newer sshd writes the names in upper and lower case, an older one in lower case alone.
setting() { # settings name-in-lower-case
    printf '%s\n' "$1" | awk -v name="$2" 'tolower($1) == name { sub(/^[^ ]* /, ""); print }'
}

# This script's settings for sshd. A root login that is stricter already stays as it is.
ssh_settings() {
    cat <<SETTINGS
# Written by porelo-setup.sh --close-server: only keys log in.
PasswordAuthentication no
KbdInteractiveAuthentication no
GSSAPIAuthentication no
HostbasedAuthentication no
SETTINGS
    [ "$ROOT_BEFORE" != yes ] || echo "PermitRootLogin prohibit-password"
}

# Whether a name is among the patterns of an Allow or Deny line: yes, no, or unknown where the pattern also
# asks for an address or is one only sshd itself can read.
listed() { # patterns name...
    patterns="$1"
    shift
    LISTED=no
    set -f
    for pattern in $patterns; do
        for name in "$@"; do
            case "$pattern" in
            *[!A-Za-z0-9._?*-]*) LISTED=unknown ;;
            *)
                # shellcheck disable=SC2254
                case "$name" in
                $pattern) [ "$LISTED" = unknown ] || LISTED=yes ;;
                esac
                ;;
            esac
        done
    done
    set +f
}

# Whether sshd admits the account at all, by its Allow and Deny lines.
is_admitted() { # settings account
    groups_of="$(id -Gn "$2")" || return 1
    listed "$(setting "$1" denyusers)" "$2"
    [ "$LISTED" = no ] || return 1
    # shellcheck disable=SC2086
    listed "$(setting "$1" denygroups)" $groups_of
    [ "$LISTED" = no ] || return 1
    allowed="$(setting "$1" allowusers)"
    if [ -n "$allowed" ]; then
        # One that asks for an address too lets nobody in here; the others may.
        listed "$(printf '%s\n' "$allowed" | tr ' ' '\n' | grep -v '^[^!]*@' || true)" "$2"
        [ "$LISTED" = yes ] || return 1
    fi
    allowed="$(setting "$1" allowgroups)"
    if [ -n "$allowed" ]; then
        # shellcheck disable=SC2086
        listed "$allowed" $groups_of
        [ "$LISTED" = yes ] || return 1
    fi
}

# Whether sshd trusts a file of keys: it and each folder up to the home are the account's or root's, and
# nobody else may write there.
is_trusted_by_sshd() { # file home uid
    while :; do
        mode="$(LC_ALL=C stat -c '%u %A' -- "$1")" || return 1
        case "$mode" in
        "$3 "?????[-]??[-]* | "0 "?????[-]??[-]*) ;;
        *) return 1 ;;
        esac
        [ "$1" != "$2" ] && [ "$1" != / ] || return 0
        set -- "$(dirname "$1")" "$2" "$3"
    done
}

# Whether a file has a key with which its owner simply logs in. Only a line that begins with the key counts:
# options may bind it to something, and sshd drops the whole line over one it does not know. Nor does a key
# count that sshd no longer takes.
has_free_key() { # file settings
    taken=",$(setting "$2" pubkeyacceptedalgorithms),"
    least="$(setting "$2" requiredrsasize)"
    LC_ALL=C sed -n 's/^[[:space:]]*\([a-z0-9@.-]*\)[[:space:]][[:space:]]*\(AAAA[A-Za-z0-9+/=]*\)\([[:space:]].*\)\{0,1\}$/\1 \2/p' "$1" |
        while read -r kind key; do
            said="$(printf '%s %s\n' "$kind" "$key" | ssh-keygen -l -f - 2>/dev/null)" || continue
            case "$kind" in
            ssh-rsa)
                case "$taken" in *,rsa-sha2-512,* | *,rsa-sha2-256,*) ;; *) continue ;; esac
                [ "${said%% *}" -ge "${least:-1024}" ] || continue
                ;;
            *) case "$taken" in *",$kind,"*) ;; *) continue ;; esac ;;
            esac
            echo found
            break
        done | grep -q found
}

# Whether an account can log in with a key while no other way is allowed. WHY_NOT says what is missing.
logs_in_by_key() { # open|closed account
    who_uid="$(passwd_field "$2" 3)"
    who_home="$(passwd_field "$2" 6)"
    who_shell="$(passwd_field "$2" 7)"
    WHY_NOT="sshd's settings for it cannot be read"
    who_settings="$(settings_of "$1" "$2")" && [ -n "$who_settings" ] || return 1
    WHY_NOT="it has no home or no shell to log in to"
    [ -n "$who_uid" ] && [ -d "$who_home" ] && [ -x "${who_shell:-/bin/sh}" ] || return 1
    WHY_NOT="sshd takes no keys (PubkeyAuthentication)"
    [ "$(setting "$who_settings" pubkeyauthentication)" = yes ] || return 1
    WHY_NOT="sshd asks for more than a key (AuthenticationMethods)"
    case " $(setting "$who_settings" authenticationmethods) " in
    *" any "* | *" publickey "*) ;;
    *) return 1 ;;
    esac
    WHY_NOT="sshd revokes keys (RevokedKeys), and which ones is not looked at here"
    # A newer sshd leaves out what is not set.
    case "$(setting "$who_settings" revokedkeys)" in none | '') ;; *) return 1 ;; esac
    if [ "$who_uid" = 0 ]; then
        WHY_NOT="sshd lets root not log in freely (PermitRootLogin)"
        case "$(setting "$who_settings" permitrootlogin)" in
        yes | prohibit-password | without-password) ;;
        *) return 1 ;;
        esac
    fi
    WHY_NOT="sshd's AllowUsers, AllowGroups, DenyUsers or DenyGroups do not clearly admit it"
    is_admitted "$who_settings" "$2" || return 1
    WHY_NOT="no key that logs in without a condition is where sshd looks for it (AuthorizedKeysFile)"
    real_home="$(readlink -f -- "$who_home")"
    for keys in $(setting "$who_settings" authorizedkeysfile); do
        keys="$(printf '%s\n' "$keys" |
            awk -v h="$who_home" -v u="$2" -v U="$who_uid" '{
                while (match($0, /%./)) {
                    token = substr($0, RSTART + 1, 1)
                    said = said substr($0, 1, RSTART - 1) \
                        (token == "h" ? h : token == "u" ? u : token == "U" ? U : token)
                    $0 = substr($0, RSTART + 2)
                }
                print said $0 }')"
        case "$keys" in
        none) continue ;;
        /*) ;;
        *) keys="$who_home/$keys" ;;
        esac
        [ -f "$keys" ] && has_free_key "$keys" "$who_settings" || continue
        if [ "$(setting "$who_settings" strictmodes)" != no ] &&
            ! is_trusted_by_sshd "$(readlink -f -- "$keys")" "$real_home" "$who_uid"; then
            WHY_NOT="$keys, or a folder above it, can be written by others, so sshd does not read it"
            continue
        fi
        # sshd opens it as the account, not as root.
        if [ "$who_uid" != 0 ] && ! setpriv --reuid "$who_uid" --regid "$(passwd_field "$2" 4)" --init-groups \
            -- cat "$keys" >/dev/null; then
            WHY_NOT="$keys cannot be read as '$2', and sshd reads it so"
            continue
        fi
        # Under SELinux sshd may only read it by its label.
        if command -v selinuxenabled >/dev/null && selinuxenabled &&
            [ -n "$(restorecon -n -v "$keys" 2>&1)" ]; then
            WHY_NOT="$keys has not the SELinux label it should have; 'restorecon $keys' sets it"
            continue
        fi
        return 0
    done
    return 1
}

login_account() {
    behind="$(calling_account)"
    echo "${behind:-root}"
}

# Whether everybody who stays can still log in with a key when SSH is opened again. KEEPS_CLOSED says who
# cannot. An account without a shell, as a service has, logs in with nothing.
every_staying_account_has_a_key() {
    KEEPS_CLOSED="it cannot be told how sshd runs here"
    find_sshd || return 1
    read_connection
    for account in $(login_account) $TAKEN; do
        if [ "$account" != "$(login_account)" ]; then
            ! is_made "$account" || continue
            case "$(passwd_field "$account" 7)" in */nologin | */false) continue ;; esac
        fi
        KEEPS_CLOSED="no key can log in as '$account'"
        logs_in_by_key open "$account" || {
            KEEPS_CLOSED="$KEEPS_CLOSED: $WHY_NOT"
            return 1
        }
    done
    KEEPS_CLOSED=
}

# Refuses a Match block that would let somebody log in without a key after all, or one of which cannot be
# told here whether it holds for this login. Asked of every file sshd itself says it reads.
refuse_match_blocks() {
    # It ends these lines as a terminal wants them.
    files="$(sshd_says as-it-is -T -ddd 2>&1 >/dev/null | tr -d '\r' |
        sed -n 's/^debug2: load_server_config: filename //p' | awk '!seen[$0]++')"
    [ -n "$files" ] || closing_refused "sshd does not say which files it reads its settings from"
    # shellcheck disable=SC2086
    found="$(printf '%s\n' "$files" | while IFS= read -r file; do
        LC_ALL=C awk -v file="$file" -v connected="$CONNECTED" -v names="$(setting "$1" usedns)" '
            {
                gsub(/["=]/, " ")
                key = tolower($1)
            }
            key == "match" {
                asked = tolower($0)
                if ((connected == "no" && asked ~ /[ \t,!](address|host|localaddress|localport)[ \t]/) ||
                    (names == "yes" && asked ~ /[ \t]host[ \t]/)) bad = "it cannot be told whether this holds for your login"
                in_block = 1
            }
            key == "include" && in_block { bad = "what is read there holds only for some logins" }
            in_block && tolower($2) != "no" && key ~ /^(passwordauthentication|kbdinteractiveauthentication|challengeresponseauthentication|skeyauthentication|gssapiauthentication|hostbasedauthentication|kerberosauthentication)$/ {
                bad = "this lets somebody log in without a key"
            }
            bad { print file ", line " FNR ": " $0 " (" bad ")"; exit }' "$file" ||
            echo "$file cannot be read"
    done)"
    [ -z "$found" ] || closing_refused "a Match block of sshd's settings stands against closing: $found"
}

# Where sshd listens: what its process and systemd's socket really hold, and what its settings name, since a
# restart takes those. Each as 'address:port', one on each line.
listening() {
    ports=
    [ -z "$SSH_SOCKET" ] || ports="$(systemctl show -p Listen --value "$SSH_SOCKET" |
        sed 's/ (Stream)/\n/g' | sed -n 's/^.*:\([0-9]*\)$/\1/p' | tr '\n' ' ')"
    ss -H -l -t -n -p | awk -v process="pid=$SSH_PROCESS," -v ports=" $ports " '
        { port = $4; sub(/.*:/, "", port) }
        index($0, process) || (index($0, "pid=1,") && index(ports, " " port " ")) { print $4 }' | sort -u
}

# One rule for each place sshd listens at that another machine can reach. An address of its own stays one:
# something else may listen on that port elsewhere.
ssh_rules() { # places
    printf '%s\n' "$1" | grep . | while IFS= read -r place; do
        port="${place##*:}"
        address="$(printf '%s' "${place%:*}" | tr -d '[]' | sed 's/%.*//')"
        case "$address" in
        127.* | ::1) ;;
        '*') echo "tcp dport $port accept" ;;
        0.0.0.0) echo "meta nfproto ipv4 tcp dport $port accept" ;;
        ::) echo "meta nfproto ipv6 tcp dport $port accept" ;;
        *:*) echo "ip6 daddr $address tcp dport $port accept" ;;
        *) echo "ip daddr $address tcp dport $port accept" ;;
        esac
    done | LC_ALL=C sort -u
}

# Whether the connection the run came through would be let in again, were it a new one.
lets_connection_in() { # places
    [ "$CONNECTED" = yes ] || return 0
    printf '%s\n' "$1" | tr -d '[]' | sed 's/%[^:]*//' |
        grep -q -F -x -e "*:$TO_PORT" -e "0.0.0.0:$TO_PORT" -e ":::$TO_PORT" -e "${TO_ADDRESS%%%*}:$TO_PORT"
}

# The firewall's rules. A packet another table lets in is still dropped here, and one another table drops is
# not let in here. Containers of root's podman and docker ask the machine itself for names, and reach each
# other through published ports. Virtual machines of libvirt ask it for an address and for names.
firewall_rules() {
    cat <<RULES
# Written by porelo-setup.sh --close-server: other machines reach nothing but SSH.
# Replaced as a whole, in one step, so there is no moment without it.
table inet $FIREWALL_TABLE
delete table inet $FIREWALL_TABLE
table inet $FIREWALL_TABLE {
    chain input {
        type filter hook input priority filter; policy drop;
        iifname "lo" accept
        ct state established,related accept
        meta l4proto { icmp, ipv6-icmp } accept
        meta nfproto ipv4 udp sport 67 udp dport 68 accept
        meta nfproto ipv6 udp sport 547 udp dport 546 accept
        iifname "podman*" meta l4proto { tcp, udp } th dport 53 accept
        iifname "virbr*" udp dport { 53, 67 } accept
        iifname "virbr*" tcp dport 53 accept
$(printf '%s\n' "$SSH_RULES" | sed 's/^/        /')
    }
    chain forward {
        type filter hook forward priority filter; policy accept;
        ct state established,related accept
        iifname "podman*" accept
        iifname "docker0" accept
        ct status dnat drop
        oifname "podman*" drop
        oifname "docker0" drop
    }
}
RULES
}

# Loaded before the network is up, and after what empties the tables. Nothing opens the server when the unit is
# stopped.
firewall_unit() {
    cat <<UNIT
# Written by porelo-setup.sh --close-server.
[Unit]
Description=Closes this server for other machines, but for SSH
DefaultDependencies=no
Wants=network-pre.target
Before=network-pre.target shutdown.target
Conflicts=shutdown.target
After=nftables.service

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=/usr/sbin/nft -f $FIREWALL_FILE
ExecReload=/usr/sbin/nft -f $FIREWALL_FILE

[Install]
WantedBy=sysinit.target
UNIT
}

# The rules again each time nftables.service has emptied the tables. The order of units cannot do that: this
# one counts as started already.
nftables_addition() {
    cat <<ADDITION
# Written by porelo-setup.sh --close-server.
[Service]
ExecStartPost=-/usr/sbin/nft -f $FIREWALL_FILE
ExecReload=-/usr/sbin/nft -f $FIREWALL_FILE
ExecStopPost=-/usr/sbin/nft -f $FIREWALL_FILE
ADDITION
}

# Whether anything of the closing is left while its file is gone: the record's line stands for all of it.
firewall_is_left() {
    [ -e "$FIREWALL_UNIT_FILE" ] || [ -e "$NFTABLES_FILE" ] || [ -n "$(loaded_table)" ]
}

loaded_table() {
    command -v nft >/dev/null || return 0
    nft list table inet "$FIREWALL_TABLE" 2>/dev/null || true
}

# What the rules look like once loaded, from a network of their own that ends with the command.
table_as_loaded() { # file
    # shellcheck disable=SC2016
    unshare -n sh -c 'nft -f "$1" && nft list table inet "$2"' sh "$1" "$FIREWALL_TABLE" 8>&-
}

# Changes nothing. Leaves in ROOT_BEFORE, PASSWORDS_BEFORE and SSH_RULES what the closing needs.
refuse_unfit_server() {
    [ "$CLOSE_SERVER" = yes ] || return 0
    say "whether this server can be closed"
    LOOKED=no ROOT_BEFORE=yes PASSWORDS_BEFORE=yes SSH_RULES="tcp dport <the ports sshd listens on> accept"
    if [ "$(id -u)" != 0 ]; then
        note "only root can look: a real run first refuses a server on which you could no longer log in"
        return 0
    fi
    for tool in "$SSHD" ssh-keygen unshare ss ip systemctl; do
        command -v "$tool" >/dev/null || closing_refused "$tool is not there, without which this cannot be judged"
    done
    LOOKED=yes
    find_sshd || closing_refused "it cannot be told how sshd runs here; it has to be started by systemd as ssh or sshd"
    read_connection
    refuse_tunnel

    [ -n "$(recorded_by_script ssh)" ] || [ ! -e "$SSH_FILE" ] && [ ! -L "$SSH_FILE" ] ||
        closing_refused "$SSH_FILE is there and is not this script's"
    if [ -z "$(recorded_by_script firewall)" ]; then
        for file in "$FIREWALL_FILE" "$FIREWALL_UNIT_FILE" "$NFTABLES_FILE"; do
            [ ! -e "$file" ] && [ ! -L "$file" ] || closing_refused "$file is there and is not this script's"
        done
        [ -z "$(loaded_table)" ] ||
            closing_refused "a firewall table '$FIREWALL_TABLE' is loaded and is not this script's"
    fi

    settings="$(sshd_says open -T)" && [ -n "$settings" ] ||
        closing_refused "sshd does not take its own settings; what it said stands above"
    PASSWORDS_BEFORE="$(setting "$settings" passwordauthentication)"
    ROOT_BEFORE="$(setting "$settings" permitrootlogin)"
    refuse_match_blocks "$settings"

    account="$(login_account)"
    # The second name is nobody's: the settings for an account without a block of its own.
    for name in "$account" porelo-setup-nobody; do
        closed="$(settings_of closed "$name")" && [ -n "$closed" ] ||
            closing_refused "sshd would not take the new settings; what it said stands above"
        for way in passwordauthentication kbdinteractiveauthentication gssapiauthentication hostbasedauthentication; do
            case "$(setting "$closed" "$way")" in
            no | '') ;;
            *) closing_refused "sshd would still have '$way yes': its settings do not read $SSHD_FOLDER first" ;;
            esac
        done
        [ "$(setting "$closed" passwordauthentication)" = no ] ||
            closing_refused "sshd does not say whether it takes passwords"
    done
    logs_in_by_key closed "$account" ||
        closing_refused "no key can log in as '$account', where this run came from: $WHY_NOT"
    note "'$account' has a key that sshd takes; whether you still have the other half of it only you can know"

    LISTENING="$(listening)"
    [ -n "$LISTENING" ] || closing_refused "it cannot be told on which port sshd listens"
    lets_connection_in "$LISTENING" ||
        closing_refused "you came in through port $TO_PORT, on which sshd is not seen to listen"
    SSH_RULES="$(ssh_rules "$LISTENING
$(setting "$settings" listenaddress)")" && [ -n "$SSH_RULES" ] ||
        closing_refused "sshd listens on no address another machine could reach"
    note "stays open: $(printf '%s\n' "$SSH_RULES" | sed 's/ accept$//' | paste -s -d , - | sed 's/,/, /g')"
}

# Writes a file as a whole or not at all.
write_whole() { # file text
    printf '   $ %s\n' "cat > $1"
    printf '%s\n' "$2" | sed 's/^/     | /'
    [ "$SHOW" != yes ] || return 0
    rm -f "$1.new" && (umask 022 && printf '%s\n' "$2" >"$1.new") && sync "$1.new" && mv -f "$1.new" "$1"
}

# Lets a running sshd read its settings again, and waits until it listens as before. One that systemd starts
# for each connection reads them then.
reload_sshd() {
    [ -n "$SSH_UNIT" ] || return 0
    run systemctl reload "$SSH_UNIT" || return 1
    waited=0
    while [ "$waited" -lt 15 ]; do
        sleep 1
        if systemctl -q is-active "$SSH_UNIT" && [ "$(listening)" = "$LISTENING" ]; then
            return 0
        fi
        waited=$((waited + 1))
    done
    return 1
}

# Puts the file back as it was after a failure, and the running sshd back to what it had. One an earlier run
# wrote stays: without it passwords would be taken again.
ssh_as_before() { # why
    if [ -n "$SSH_TEXT_BEFORE" ]; then
        (umask 022 && printf '%s\n' "$SSH_TEXT_BEFORE" >"$SSH_FILE.new") && mv -f "$SSH_FILE.new" "$SSH_FILE" ||
            echo "porelo-setup: $SSH_FILE cannot be put back as it was" >&2
    else
        rm -f "$SSH_FILE"
    fi
    rm -f "$SSH_FILE.new"
    if [ -n "$SSH_UNIT" ]; then
        sshd_says as-it-is -t && { reload_sshd || systemctl restart "$SSH_UNIT"; } ||
            echo "porelo-setup: sshd does not run as before; do not end this session, look at 'systemctl status $SSH_UNIT'" >&2
    fi
    rm -f "$SSH_UNREAD"
    echo "porelo-setup: only keys were to log in, but $1; SSH is as it was before" >&2
    exit 5
}

close_ssh() {
    say "only keys log in"
    text="$(ssh_settings)"
    if [ "$LOOKED" = yes ] && [ -f "$SSH_FILE" ] && [ "$(cat "$SSH_FILE")" = "$text" ] && [ ! -e "$SSH_UNREAD" ]; then
        note "$SSH_FILE already says this"
        return 0
    fi
    SSH_TEXT_BEFORE="$(cat "$SSH_FILE" 2>/dev/null || true)"
    [ -n "$(recorded_by_script ssh)" ] ||
        add_line "\"ssh\",\"path\":\"$SSH_FILE\",\"passwords\":\"$PASSWORDS_BEFORE\",\"root\":\"$ROOT_BEFORE\""
    changed ssh
    [ "$SHOW" = yes ] || : >"$SSH_UNREAD"
    write_whole "$SSH_FILE" "$text" || ssh_as_before "$SSH_FILE cannot be written"
    if [ "$SHOW" = yes ]; then
        note "sshd checks this with 'sshd -t' and 'sshd -T' before it is told to read it"
        printf '   $ %s\n' "systemctl reload ${SSH_UNIT:-ssh.service}"
        return 0
    fi
    sshd_says as-it-is -t || ssh_as_before "sshd does not take the file"
    [ "$(setting "$(sshd_says as-it-is -T)" passwordauthentication)" = no ] ||
        ssh_as_before "sshd's settings still allow passwords"
    reload_sshd || ssh_as_before "sshd did not come back after reading its settings"
    rm -f "$SSH_UNREAD"
}

firewall_failed() { # why
    echo "porelo-setup: $1, so other machines may still reach more than SSH; run this again once that is settled" >&2
    exit 5
}

close_firewall() {
    say "other machines reach nothing but SSH"
    rules="$(firewall_rules)"
    unit="$(firewall_unit)"
    addition="$(nftables_addition)"
    if [ -n "$EXPECTED_TABLE" ] && [ "$(cat "$FIREWALL_FILE" 2>/dev/null)" = "$rules" ] &&
        [ "$(cat "$FIREWALL_UNIT_FILE" 2>/dev/null)" = "$unit" ] &&
        [ "$(cat "$NFTABLES_FILE" 2>/dev/null)" = "$addition" ] &&
        systemctl -q is-enabled "$FIREWALL_UNIT" && systemctl -q is-active "$FIREWALL_UNIT" &&
        [ "$(loaded_table)" = "$EXPECTED_TABLE" ]; then
        note "the firewall already does this"
        return 0
    fi
    [ -n "$(recorded_by_script firewall)" ] ||
        add_line "\"firewall\",\"path\":\"$FIREWALL_FILE\",\"unit\":\"$FIREWALL_UNIT\""
    changed firewall
    for folder in "${FIREWALL_FILE%/*}" "${NFTABLES_FILE%/*}"; do
        [ -d "$folder" ] || run mkdir -m 755 "$folder" || firewall_failed "$folder cannot be made"
    done
    write_whole "$FIREWALL_FILE" "$rules" || firewall_failed "$FIREWALL_FILE cannot be written"
    write_whole "$FIREWALL_UNIT_FILE" "$unit" || firewall_failed "$FIREWALL_UNIT_FILE cannot be written"
    write_whole "$NFTABLES_FILE" "$addition" || firewall_failed "$NFTABLES_FILE cannot be written"
    run systemctl daemon-reload || firewall_failed "systemd does not read its units again"
    run systemctl -q enable "$FIREWALL_UNIT" || firewall_failed "the firewall would not be loaded at a start"
    run systemctl restart "$FIREWALL_UNIT" || firewall_failed "the firewall cannot be loaded"
    [ "$SHOW" = yes ] || [ "$(loaded_table)" = "$EXPECTED_TABLE" ] ||
        firewall_failed "the firewall is not loaded as it was written"
}

close_server() {
    # Looked at again: what was installed since may have changed sshd.
    refuse_unfit_server
    ensure packages nftables
    EXPECTED_TABLE=
    if [ "$LOOKED" = yes ] && command -v nft >/dev/null; then
        # Before SSH is touched: a kernel without nftables ends here.
        tried="$(mktemp /run/porelo-closing.XXXXXX)"
        firewall_rules >"$tried"
        EXPECTED_TABLE="$(table_as_loaded "$tried")" || EXPECTED_TABLE=
        rm -f "$tried"
    fi
    [ "$SHOW" = yes ] || [ -n "$EXPECTED_TABLE" ] ||
        closing_refused "nft does not take the firewall's rules; what it said stands above"
    close_ssh
    close_firewall
    case " $PARTS " in
    *" ssh "* | *" firewall "*) note "log in from another window before you end this session" ;;
    esac
}

# Takes this script's own part away again. What the record names goes last, so that a run that broke off
# finds the line and does this again.
undo_closing() { # firewall|ssh
    TAKING=yes
    if [ "$1" = ssh ]; then
        say "SSH as it was before"
        find_sshd || taking_off_failed "it cannot be told how sshd runs here"
        LISTENING="$(listening)"
        sshd_says open -t || taking_off_failed "sshd would not take its settings without $SSH_FILE"
        # Emptied first: that is what sshd reads.
        run truncate -s 0 "$SSH_FILE" || taking_off_failed "$SSH_FILE cannot be emptied"
        reload_sshd || taking_off_failed "sshd did not come back after reading its settings; do not end this session"
        run rm -f "$SSH_FILE" "$SSH_UNREAD" || taking_off_failed "$SSH_FILE cannot be removed"
        return 0
    fi
    say "the firewall as it was before"
    if [ -e "$FIREWALL_UNIT_FILE" ]; then
        run systemctl -q disable "$FIREWALL_UNIT" || taking_off_failed "$FIREWALL_UNIT cannot be switched off"
        run systemctl stop "$FIREWALL_UNIT" || taking_off_failed "$FIREWALL_UNIT cannot be stopped"
    fi
    run rm -f "$FIREWALL_UNIT_FILE" "$NFTABLES_FILE" || taking_off_failed "$FIREWALL_UNIT_FILE cannot be removed"
    run systemctl daemon-reload || taking_off_failed "systemd does not read its units again"
    if [ -n "$(loaded_table)" ]; then
        run nft delete table inet "$FIREWALL_TABLE" || taking_off_failed "the firewall's table cannot be removed"
    fi
    run rm -f "$FIREWALL_FILE" || taking_off_failed "$FIREWALL_FILE cannot be removed"
    rmdir "${FIREWALL_FILE%/*}" "${NFTABLES_FILE%/*}" 2>/dev/null || true
}
