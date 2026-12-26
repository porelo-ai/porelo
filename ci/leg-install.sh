#!/bin/sh
# Installs what ci/leg-build.sh built into the account that runs it, where a package would put it: the binaries
# ci/leg-binaries names (an agent as an adapter of its own, the rest on the PATH), the stub's provider, the egress lists, and the
# stub build reader under the forge name the suite's projects give it.
#
# Run from the tree's root after ci/leg-build.sh. LegTreePathsTest in acceptance/legs, which runs in builds with
# -Ptools, checks every path here and in ci/leg-binaries against the reactor's modules and the image names their poms
# give, and runs this script against a tree laid out as a build leaves it.
set -eu
bin="$HOME/.local/bin"
share="${XDG_DATA_HOME:-$HOME/.local/share}/porelo"
mkdir -p "$bin" "$share/adapters" "$share/providers" "$share/egress"
agents=0
while read -r binary; do
    [ -n "$binary" ] || continue
    case "$binary" in
    # Root's program: only its package installs it, at /usr/sbin, never on an account's PATH.
    */porelo-host) ;;
    # What the client's package and archives carry beside the program, no programs themselves.
    *.cdx.json | */THIRD-PARTY-NOTICES) ;;
    */porelo-agent-*)
        name="${binary##*/porelo-agent-}"
        install -D -m 0755 "$binary" "$share/adapters/$name/adapter"
        chmod go-w "$share/adapters/$name"
        agents=$((agents + 1))
        ;;
    *) cp "$binary" "$bin/" ;;
    esac
done <ci/leg-binaries
[ "$agents" -gt 0 ] || {
    echo "ci/leg-binaries names no agent, so no scenario that starts a task can run" >&2
    exit 1
}
cp agents/stub/providers/*.yaml "$share/providers/"
cp egress/*.yaml "$share/egress/"
if [ -x builds/stub/target/porelo-build-stub ]; then
    install -D -m 0755 builds/stub/target/porelo-build-stub "$share/adapters/stub-forge/adapter"
    chmod go-w "$share/adapters/stub-forge"
fi
if [ -f ecosystems/stub/target/porelo-ecosystem-stub ]; then
    install -D -m 0755 ecosystems/stub/target/porelo-ecosystem-stub "$share/adapters/stub-ecosystem/adapter"
    chmod go-w "$share/adapters/stub-ecosystem"
fi
