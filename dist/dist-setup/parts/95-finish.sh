# shellcheck shell=sh
say_the_end() {
    say "prepared"
    if [ "$PORELO_WANTED" = yes ] && [ "$ACCOUNT_WANTED" = yes ]; then
        say_what_is_left
    fi
    say_what_changed
}

say_what_is_left() {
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
}

say_what_changed() {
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
            printf '{"v":1,"changed":false,"parts":[]}\n' >&3
        else
            printf '{"v":1,"changed":true,"parts":["%s"]}\n' "$(printf '%s' "$PARTS" | sed 's/ /","/g')" >&3
        fi
    fi
}
