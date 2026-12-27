#!/usr/bin/env bash
# Runs the tests of what a client needs of its system with Maven, on macOS and Windows, and sums them up:
#   client-tests.sh
# A failing class does not end the others; the exit code is 1 when a test failed.
set -uo pipefail

system=$(uname -s) log=target/client-tests.log
mkdir -p target
maven=./mvnw
case $system in
MINGW* | MSYS*) system=Windows maven=./mvnw.cmd ;;
esac

wire='OwnerOnlyPathsTest,OwnerOnlyFolderTest,ProgramWritersTest'
process='OwnerOnlyPathsOnWindowsTest,XdgPathsTest,WindowsSshTest,WindowsFoldersTest,IgnoredChildSignalTest,ProcessCommandRunnerTest,BoundedCommandRunnerTest'
process+=',AccountEnvironmentTest,HiddenLineTest,OfferedPipeTest'
vault='SshAgentClientTest,PrivateDirectoryTest'
account='AccountConfigPlaceTest,FileLocksTest,KeePassXcPlaceTest,RemoteStartConnectionTest#thePinsFileIsClosedToEveryOtherAccount'
account+=',HostKeysOfAServerTest'
tree='TreeOverSshTest,TreeRepositoryHistoryTest,RepositoryFileJudgeTest,CardProposalsTest'
if [ "$system" = Windows ]; then
    # A process costs far more there, so of the longest class the ones that judge signatures and the trust record.
    tree+=',GitTreeStoreTest#anUnsignedChangeToTheOwnersIsRefused'
    for each in aFirstOwnersFileSignedBySomebodyItDoesNotNameIsRefused \
        anOwnersSignatureCopiedOntoAnotherChangeIsRefused aStrangerWithAFiledCardChangesNoMembers \
        aCardFromSomebodyElsesCommitIsRefusedThoughTheCardItselfIsSigned \
        aKeyHandedOnCarriesTheRightsAndTheOldKeyHoldsNoneAgain anOwnersReplacementRevokesTheOldKeyEverywhere \
        aCardHandedOnFromARevokedKeyIsRefusedUnderAnyLogin aReadKeepsARecordOwnerOnlyAndWhole \
        anOlderStateServedAgainIsRefusedAndTheRecordStays aRecordOpenToOthersOrALinkIsDiscarded \
        aRecordWhoseCardIsNotTheOneItNamesIsDiscarded aRevokedKeyStaysRevokedAcrossARecord \
        aRevokedKeyIsSaidOfItsCard; do
        tree+=+$each
    done
else
    tree+=',GitTreeStoreTest'
    # It needs a pipe that a file system keeps.
    account+=',PipeSessionTest'
fi

"$maven" -B -s settings.xml test -pl apps/app -am -Dspotless.check.skip=true -Dsurefire.failIfNoSpecifiedTests=false \
    -Dporelo.tests.excluded=probe -Dmaven.test.failure.ignore=true \
    "-Dtest=$wire,$process,$vault,$account,$tree" >"$log" 2>&1
code=$?
# Every class with its count, then each failure with its first lines.
grep -E 'Tests run:.*(in |Time elapsed)|BUILD |ERROR.*COMPILATION|SKIPPED' "$log"
[ "$code" = 0 ] || tail -80 "$log"
if grep -qE 'Tests run:.*(Failures: [1-9]|Errors: [1-9])' "$log"; then
    grep -E --after-context=12 '<<< (FAILURE|ERROR)!' "$log" | head -600
    code=1
fi
# A class that a tag or a name leaves out makes no run red by itself.
for each in ${wire//,/ } ${process//,/ } ${vault//,/ } ${account//,/ } ${tree//,/ }; do
    grep -qE "Tests run:.*\\.${each%%#*}[[:space:]]*\$" "$log" || {
        echo "${each%%#*} did not run"
        code=1
    }
done
exit "$code"
