#!/bin/sh
# How this tree is built on a rented machine: for its acceptance suite (acceptance/legs) and, by the machine images'
# build in porelo-buildtools, to prove an image can build it. The modules the suite installs and what they need.
#
# Run from the tree's root with the pinned GraalVM on the PATH. The one argument, if given, is the run number the
# snapshot version is stamped with. The module list is checked against the reactor by LegBuildScriptTest in
# acceptance/legs, which runs in builds with -Ptools, so a regrouping that breaks it fails there and not on a rented
# machine.
set -eu
MODULES=apps/app,daemon,client,host,hooks,agents/stub,builds/stub,ecosystems/stub
# porelo's settings.xml, where the build tooling's snapshots come from; the machine has none of its own. The code
# style, the shared files and the contracts' comparison with their last release are the Build job's to check, and a
# rented machine has no shfmt to check the style with. Two modules at once, so hooks and the stubs build beside app
# and the daemon and host that need it; each image peaks under 4 GiB on a leg's machine.
exec ./mvnw -B -s settings.xml -T 2 -Pnative -DskipTests -Dspotless.check.skip=true -Dporelo.shared.skip=true -Djapicmp.skip=true package ${1:+-Dporelo.snapshot.run=$1} -pl "$MODULES" -am
