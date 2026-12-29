# shellcheck shell=sh
require_podman() {
    # Asked of this system's own package source before anything is installed: Porelo refuses podman 4,
    # and a release that offers only podman 4 - Ubuntu 24.04 offers 4.9.3 - would otherwise be
    # "prepared" into a machine 'porelo doctor' fails. Measured on a fresh 24.04 by the interface's
    # wizard. Taking podman from a newer release is not an option either: on 24.04 it upgrades libc and
    # some 150 packages with it. So the release is refused, by what it offers rather than by its name.
    say "the podman this system offers"
    if [ "$SHOW" = yes ]; then
        if [ "$FAMILY" = apt ]; then
            printf '   $ %s\n' "apt-get update -qq && apt-cache policy podman"
        else
            printf '   $ %s\n' "dnf -q repoquery --latest-limit=1 --queryformat '%{version}' podman"
        fi
        note "anything older than podman 5 stops here, before a package is installed"
    else
        if [ "$FAMILY" = apt ]; then
            refresh_lists
            OFFERED="$(LC_ALL=C apt-cache policy podman | sed -n 's/^ *Candidate: *//p')"
        else
            OFFERED="$(dnf -q repoquery --latest-limit=1 --queryformat '%{version}\n' podman)" || {
                echo "porelo-setup: the package sources cannot be read; what is wrong stands above" >&2
                exit 5
            }
            OFFERED="$(printf '%s\n' "$OFFERED" | sed '/^$/d' | tail -1)"
        fi
        # An epoch ('1:5.4.2') and a Debian revision ('5.4.2+ds1-2') both come after or before the major.
        OFFERED_MAJOR="$(printf '%s' "${OFFERED#*:}" | sed -n 's/^\([0-9][0-9]*\).*/\1/p')"
        if [ -z "$OFFERED_MAJOR" ] || [ "$OFFERED_MAJOR" -lt 5 ]; then
            echo "porelo-setup: ${PRETTY_NAME:-$ID} offers podman ${OFFERED:-nothing}, and Porelo needs podman 5 or newer." >&2
            echo "Nothing was installed. Ubuntu 26.04, Debian 13 and current Fedora offer it." >&2
            exit 3
        fi
        note "podman $OFFERED"
    fi
}

# How packages are installed here, and what an install leaves out beside it.
INSTALL=
INSTALL_CHOICE=
# What rootless podman needs and a minimal image leaves out: uidmap, slirp4netns, passt, fuse-overlayfs and
# crun. podman itself, catatonit and acl are named too, so that the base is whole without the porelo package.
BASE_PACKAGES=
choose_package_manager() {
    if [ "$FAMILY" = apt ]; then
        export DEBIAN_FRONTEND=noninteractive
        INSTALL="apt-get -o DPkg::Lock::Timeout=300 -o Acquire::Retries=5 install -y -qq"
        BASE_PACKAGES="ca-certificates curl gnupg uidmap slirp4netns passt fuse-overlayfs crun podman catatonit acl"
    else
        INSTALL="dnf install -y -q"
        BASE_PACKAGES="ca-certificates curl gnupg2 shadow-utils slirp4netns passt fuse-overlayfs crun podman catatonit acl"
    fi
}

install_parts() {
    say "the packages Porelo shells out to"
    [ "$FAMILY" != apt ] || refresh_lists
    # shellcheck disable=SC2086
    ensure packages $BASE_PACKAGES
}
