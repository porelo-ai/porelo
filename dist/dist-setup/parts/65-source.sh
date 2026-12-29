# shellcheck shell=sh
# A file that was there before is not Porelo's addition, also where its content is changed.
record_source() { # file
    [ -e "$1" ] || add_line "\"source\",\"path\":\"$1\""
}

add_source() {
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
            KEY_FILE=$(mktemp /run/porelo-setup.XXXXXX)
            KEY_HOME=$(mktemp -d /run/porelo-setup.XXXXXX)
            curl -fsSL --connect-timeout 30 --max-time 300 --retry 5 --retry-connrefused \
                "$BASE/api/security/keypair/porelo-packages/public" -o "$KEY_FILE"
            if ! gpg --homedir "$KEY_HOME" --show-keys --with-colons "$KEY_FILE" 2>/dev/null |
                grep -q "^fpr:::::::::$KEY_FINGERPRINT:"; then
                rm -rf "$KEY_FILE" "$KEY_HOME"
                echo "porelo-setup: the repository key is not $KEY_FINGERPRINT; neither the key nor the repository was added" >&2
                exit 3
            fi
            # Dearmored, not the .asc: apt wants the binary form at that path, and the armored file
            # fails with a verification error that never mentions the format.
            record_source /usr/share/keyrings/porelo.gpg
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
            record_source /etc/apt/sources.list.d/porelo.list
            echo "$SOURCE_LINE" >/etc/apt/sources.list.d/porelo.list
            note "wrote /etc/apt/sources.list.d/porelo.list"
        fi
        refresh_lists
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
            record_source "$REPO"
            printf '%s\n' "$REPO_BODY" >"$REPO"
            note "wrote $REPO"
        fi
        refresh_lists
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
}
