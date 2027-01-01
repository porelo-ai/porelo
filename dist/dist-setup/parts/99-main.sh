# shellcheck shell=sh
# Called in the last line alone, so the shell has read the whole script before anything runs: a download
# that broke off runs nothing, one read from standard input loses nothing to a command that reads it too,
# and the script may be taken away while it runs.
main() {
    read_options "$@"
    refuse_unfit_options
    read_system
    if [ "$INSPECT" = yes ]; then
        inspect_machine
        exit 0
    fi
    refuse_unknown_system
    choose_channel
    require_root
    # Whoever owns the caller's folder could swap what is read there as root.
    unset TMPDIR
    if [ "$TAKE_OFF" = yes ]; then
        take_off
        exit 0
    fi
    # Else a shell may take what the person interrupted for a try that failed, and try it again.
    trap 'exit 130' INT

    if [ "$ACCOUNT_WANTED" = yes ]; then
        say "preparing ${PRETTY_NAME:-$ID} for Porelo, tasks running as '$USER_NAME'"
    else
        say "preparing ${PRETTY_NAME:-$ID} for Porelo, without an account"
    fi
    require_systemd
    choose_package_manager
    if [ "$LIST" = yes ]; then
        read_aside
        SHOW=no
        require_podman
        list_catalogue
        exit 0
    fi
    require_podman
    open_record
    refuse_unfit_server
    install_parts
    add_source
    if [ "$PORELO_WANTED" = yes ]; then
        install_porelo
    fi
    if [ "$WITH_GVISOR" = yes ]; then
        install_gvisor
    fi
    if [ "$ACCOUNT_WANTED" = yes ]; then
        set_up_account
    fi
    set_up_between_users
    if [ "$CLOSE_SERVER" = yes ]; then
        close_server
    fi
    say_the_end
}

main "$@"
