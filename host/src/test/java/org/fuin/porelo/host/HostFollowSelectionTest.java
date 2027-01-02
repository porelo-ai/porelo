package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.HostJson.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostFollowSelectionTest {
    @TempDir Path directory;
    FollowFixture f;

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
        f.migrated();
    }

    private void rows() {
        f.verified.put(
                "repositories",
                new LinkedHashMap<>(
                        Map.of(
                                "one",
                                Map.of(
                                        "review",
                                        "required",
                                        "central",
                                        "https://forge.example.org/acme/one.git"),
                                "two",
                                Map.of(
                                        "review",
                                        "required",
                                        "central",
                                        "https://forge.example.org/acme/two.git"))));
    }

    @Test
    void pushConfigurationKeepsTheVerifiedProjectKeyBesideItsForgeName() throws Exception {
        // Losing a verified alias can make a person release an unintended repository.
        f.verified.put(
                "repositories",
                Map.of(
                        "component",
                        Map.of(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/engine.git")));
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(
                        f.inputs.stream()
                                .filter(
                                        text ->
                                                text.startsWith(
                                                        "# Written by porelo-host org follow"))
                                .toList()
                                .getLast())
                .as("the follow carries both identities from the verified file")
                .contains("repository engine component https://forge.example.org/acme/engine.git");
    }

    private static Map<String, Object> row(Object value) {
        return (Map<String, Object>) value;
    }

    @Test
    void aProjectKeyCannotNameAnotherCentralsRepositoryWithTheSameBasename() throws Exception {
        // A stale migration must not silently bind a project key to the wrong central destination.
        f.verified.put(
                "repositories",
                Map.of(
                        "component",
                        Map.of(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/elsewhere/code.git")));
        assertThatThrownBy(() -> f.refresh(ProjectFixture.CENTRAL_TOKEN))
                .as("the verified address must match the forge's recorded migration")
                .isInstanceOf(HostRefusal.class);
        assertThat(f.inputs)
                .as("no member receives a misleading alias")
                .noneMatch(
                        text ->
                                text.startsWith("# Written by porelo-host org follow")
                                        && text.contains("repository code component "));
    }

    private Map<String, Object> status(String project) {
        return row(
                ((List<?>) new HostOrganization(f.host).status().get("projects"))
                        .stream()
                                .filter(v -> project.equals(row(v).get("project")))
                                .findFirst()
                                .orElseThrow());
    }

    @Test
    void pushConfigurationsRunAsEachMemberAndAreRemovedWithMembership() throws Exception {
        f.run();
        final var writes =
                f.commands.stream()
                        .filter(
                                a ->
                                        a.stream()
                                                .anyMatch(
                                                        v ->
                                                                v.contains(
                                                                        "cat > \"$d/$1.conf.new\"")))
                        .toList();
        assertThat(writes).hasSize(2);
        assertThat(writes)
                .allSatisfy(
                        a ->
                                assertThat(a)
                                        .containsSequence("runuser", "-u")
                                        .doesNotContain("root"));
        f.answer.put("projects", List.of());
        f.run();
        assertThat(f.commands)
                .anyMatch(
                        a ->
                                a.stream()
                                        .anyMatch(
                                                v ->
                                                        v.startsWith(
                                                                "rm -f \"$HOME/.config/porelo-host/push")));
    }

    // Harm: a member pushes approved work to an address no read key confirms.
    @ParameterizedTest
    @ValueSource(strings = {"no entry", "key_id 0", "another repository"})
    void invalidCentralUrlsNeverBecomeMemberPushConfigurations(String defect) throws Exception {
        switch (defect) {
            case "no entry" ->
                    f.write(FollowFixture.ORG + "read/projects/alpha/repositories.json", "[]");
            case "key_id 0" -> f.centralEntry("code", ProjectFixture.ADDRESS, 0);
            default -> f.centralEntry("code", "https://forge.example.org/acme/other.git", 1);
        }
        assertThatThrownBy(f::run)
                .hasMessageContaining("alpha/code has no valid central address to push to");
        assertThat(f.inputs)
                .noneMatch(text -> text.startsWith("# Written by porelo-host org follow"));
    }

    @Test
    void aManifestThatDoesNotReadGivesNoPushConfiguration() throws Exception {
        f.write(FollowFixture.ORG + "read/projects/alpha/repositories.json", "{not json");
        assertThatThrownBy(f::run)
                .hasMessageContaining(
                        "alpha: a repository has no valid central address to push to");
        assertThat(f.inputs)
                .noneMatch(text -> text.startsWith("# Written by porelo-host org follow"));
    }

    // Harm: a member pushes a repository made by hand over central's of the same name.
    @Test
    void aRepositoryMadeByHandAfterATakeOffGetsNoPushConfiguration() throws Exception {
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.project.repositories).doesNotContainKey("alpha/two");
        f.project.repositories.put(
                "alpha/two", new LinkedHashMap<>(Map.of("name", "two", "original_url", "")));
        f.inputs.clear();
        assertThatThrownBy(f::run)
                .hasMessageContaining("alpha/two has no valid central address to push to");
        assertThat(f.pushConfigurations())
                .as("the project's other repositories stay usable")
                .isNotEmpty()
                .allSatisfy(
                        text ->
                                assertThat(text)
                                        .contains("repository one ")
                                        .doesNotContain("repository two "));
    }

    // Harm: a member's push sends the person's token to another forge than the organization's.
    @Test
    void anEntryAtAnotherForgeNeverBecomesAMemberPushConfiguration() throws Exception {
        f.centralEntry("code", "https://elsewhere.example.org/acme/code.git", 1);
        assertThatThrownBy(f::run)
                .hasMessageContaining("central forge differs from the organization's forge");
        assertThat(f.inputs)
                .noneMatch(text -> text.startsWith("# Written by porelo-host org follow"));
    }

    // Harm: a repository that was landed, not migrated, leaves its project's members unable to
    // push.
    @Test
    void theEntrysAddressReachesThePushConfigurationWhereTheForgeHasNone() throws Exception {
        f.project.repositories.get("alpha/code").put("original_url", "");
        f.centralEntry("code", "git@forge.example.org:acme/code.git", 1);
        f.run();
        assertThat(
                        f.inputs.stream()
                                .filter(
                                        text ->
                                                text.startsWith(
                                                        "# Written by porelo-host org follow")))
                .as("the ssh form of the entry is written as central's https address")
                .isNotEmpty()
                .allMatch(
                        text -> text.contains("repository code " + ProjectFixture.ADDRESS + "\n"));
    }

    @Test
    void aRemovedProjectDeletesEveryPreviousMembersPushConfiguration() throws Exception {
        f.run();
        // The first follow takes it from everybody else its progress says nothing of.
        f.commands.clear();
        f.answer.put("projects", List.of());
        f.run();
        final var removals =
                f.commands.stream()
                        .filter(
                                a ->
                                        a.stream()
                                                .anyMatch(
                                                        v ->
                                                                v.startsWith(
                                                                        "rm -f \"$HOME/.config/porelo-host/push")))
                        .toList();
        assertThat(removals).hasSize(2);
        assertThat(removals).anyMatch(a -> a.contains("bob")).anyMatch(a -> a.contains("charlie"));
    }

    @Test
    void newlyMigratedRepositoriesReachMembersPushConfigurationsImmediately() throws Exception {
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        final var configurations =
                f.inputs.stream()
                        .filter(text -> text.startsWith("# Written by porelo-host org follow"))
                        .toList();
        assertThat(configurations.getLast()).contains("repository one ", "repository two ");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRepositoryNoLongerSelectedIsTakenOffWithoutATokenEvenWhenOneIsOffered(boolean token)
            throws Exception {
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one"));
        if (token) {
            // A take-off alone needs no token: it is refused, and the next pass takes it off.
            assertThatThrownBy(() -> f.refresh(ProjectFixture.CENTRAL_TOKEN))
                    .hasMessageContaining("nothing on this host waits for a token");
        }
        f.run();
        assertThat(f.project.repositories).containsKey("alpha/one").doesNotContainKey("alpha/two");
        assertThat(f.item().get("taken"))
                .asList()
                .doesNotContain("https://forge.example.org/acme/two.git");
        assertThat(
                        f.inputs.stream()
                                .filter(
                                        text ->
                                                text.startsWith(
                                                        "# Written by porelo-host org follow"))
                                .toList()
                                .getLast())
                .doesNotContain("repository two ");
    }

    @Test
    void unpushedWorkHoldsARepositoryAndTheNextFollowRetriesIt() throws Exception {
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one"));
        f.project.localCommits = "d".repeat(40) + "\n";
        f.run();
        assertThat(f.project.repositories).containsKey("alpha/two");
        assertThat(f.item().get("why")).asString().contains("held on this host");
        f.project.localCommits = "a".repeat(40) + "\n";
        f.run();
        assertThat(f.project.repositories).doesNotContainKey("alpha/two");
    }

    @Test
    void aProjectsOwnCentralNameStaysEvenWhenItsAliasIsNoLongerSelected() throws Exception {
        rows();
        final var map = row(f.verified.get("repositories"));
        map.put("own", Map.of("review", "required", "central", ProjectFixture.ADDRESS));
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.project.repositories).containsKey("alpha/code");
    }

    @Test
    void anotherSelectedAliasKeepsTheSameCentralRepository() throws Exception {
        rows();
        row(f.verified.get("repositories"))
                .put(
                        "alias",
                        Map.of(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/two.git"));
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one", "alias"));
        f.run();
        assertThat(f.project.repositories).containsKey("alpha/two");
    }

    @Test
    void theProjectRecordNamesTheRepositoriesTheCardNames() throws Exception {
        // A record naming none reads as the whole project carried, so every reader asks them all.
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.json(FollowFixture.ORG + "projects/alpha.json").get("repositories"))
                .as("the card's repositories, as the record's readers name them")
                .isEqualTo(List.of("one"));
    }

    @Test
    void aCardNameNoRecordReaderTakesIsLeftOutOfTheRecord() throws Exception {
        // One name the record's readers refuse made every reader of that record refuse it.
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        // The card takes [a-z0-9._-]; a record's reader refuses an underscore or a leading hyphen.
        f.project().put("repositories", List.of("one", "not_a_name", "-two"));
        f.run();
        assertThat(f.json(FollowFixture.ORG + "projects/alpha.json").get("repositories"))
                .as("only names a record's reader takes")
                .isEqualTo(List.of("one"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCardNamingNoRepositoryPublishesARecordNamingNone(boolean empty) throws Exception {
        // Absent or empty carries the whole project, which a record says by naming none.
        rows();
        if (empty) {
            f.project().put("repositories", List.of());
        }
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.json(FollowFixture.ORG + "projects/alpha.json"))
                .as("no repositories named")
                .doesNotContainKey("repositories");
    }

    @Test
    void takingOffWithoutATokenNamesTheDeployKeyLeftAtCentral() throws Exception {
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.journal.toString()).contains("read-only deploy key", "stays at", "two.git");
    }

    @Test
    void removalHoldsEveryRefUntilItsCommitsReachCentral() throws Exception {
        f.run();
        f.project.localCommits = "d".repeat(40) + "\n";
        f.answer.put("projects", List.of());
        f.run();
        assertThat(f.item()).containsEntry("state", "held");
        assertThat(f.item().get("why")).asString().contains("unpushed commits");
        f.project.localCommits = "a".repeat(40) + "\n";
        f.run();
        assertThat(f.progress()).doesNotContainKey("alpha");
        assertThat(Files.exists(f.path("/etc/porelo-host/projects/alpha.conf"))).isFalse();
    }

    @Test
    void anUnverifiableRemovalKeepsTheProjectAndItsSafeReason() throws Exception {
        f.run();
        f.project.gitFailure = 1;
        f.answer.put("projects", List.of());
        f.run();
        assertThat(f.progress()).containsKey("alpha");
        assertThat(f.item().get("why")).isNotNull();
        assertThat(Files.exists(f.path("/etc/porelo-host/projects/alpha.conf"))).isTrue();
    }

    @Test
    void recreatedForgeOrganizationsDiscardOldMigrationProgress() throws Exception {
        rows();
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        Files.delete(f.path("/etc/porelo-host/projects/alpha.conf"));
        f.project.organizations.clear();
        f.project.repositories.clear();
        for (LandingForge each : f.landings.values()) each.lose();
        f.project.teams.clear();
        f.project.users.remove("porelo-publisher-alpha");
        f.run();
        assertThat(f.project.repositories).containsKeys("alpha/code", "alpha/one", "alpha/two");
    }

    @Test
    void statusShowsTakenWaitingAndLocalRepositories() throws Exception {
        rows();
        row(f.verified.get("repositories"))
                .put("local", fields("review", "required", "central", null));
        f.run();
        final var rows = (List<?>) status("alpha").get("repositories");
        assertThat(rows)
                .anySatisfy(
                        v ->
                                assertThat(row(v))
                                        .containsEntry("repository", "one")
                                        .containsEntry("state", "waiting"))
                .anySatisfy(
                        v ->
                                assertThat(row(v))
                                        .containsEntry("repository", "local")
                                        .containsEntry("state", "no-central"));
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat((List<?>) status("alpha").get("repositories"))
                .anySatisfy(
                        v ->
                                assertThat(row(v))
                                        .containsEntry("repository", "one")
                                        .containsEntry("state", "taken"));
    }

    @Test
    void choosingALocalOnlyRepositoryDoesNotGiveTheProjectAFailure() throws Exception {
        f.verified.put(
                "repositories", fields("local", fields("review", "required", "central", null)));
        f.run();
        assertThat(status("alpha")).containsEntry("why", null);
    }

    @Test
    void identicalWaitingReasonsAreGroupedOnceInProjectStatus() throws Exception {
        rows();
        f.run();
        assertThat(status("alpha").get("why")).isEqualTo("one, two: waits for a central token");
    }

    @Test
    void ownRepositoryRowsCountAsTakenByTheProjectMigration() throws Exception {
        f.verified.put(
                "repositories",
                fields("own", fields("review", "required", "central", ProjectFixture.ADDRESS)));
        f.run();
        assertThat((List<?>) status("alpha").get("repositories"))
                .anySatisfy(
                        v ->
                                assertThat(row(v))
                                        .containsEntry("repository", "own")
                                        .containsEntry("state", "taken"));
    }

    @Test
    void anUnreadProjectFileNamesNoRepositoryRows() throws Exception {
        f.verifyCode = 65;
        f.run();
        assertThat(status("alpha").get("repositories")).asList().isEmpty();
    }

    @Test
    void statusUsesThePublishedCentralMeasurement() throws Exception {
        f.verified.put(
                "repositories",
                fields("own", fields("review", "required", "central", ProjectFixture.ADDRESS)));
        f.run();
        final var rows = (List<?>) status("alpha").get("repositories");
        assertThat(row(row(rows.getFirst()).get("central"))).containsEntry("state", "up-to-date");
    }

    @Test
    void oneProjectsLockRemovesItsIdentitiesWithoutTouchingAnotherProject() throws Exception {
        f.run();
        final var beta = FollowFixture.project("beta");
        beta.put("members", List.of(fields("login", "bob", "role", "developer", "locked", false)));
        f.answer.put("projects", List.of(f.project(), beta));
        f.run();
        ((List<String>) f.project.teams.get(1L).get("members")).add("stranger");
        row(((List<?>) f.project().get("members")).getFirst()).put("locked", true);
        f.project.calls.clear();
        f.run();
        assertThat(f.project.calls)
                .anyMatch(
                        call ->
                                call.method().equals("DELETE")
                                        && call.path().equals("/api/v1/teams/1/members/bob"));
        assertThat(f.project.calls)
                .anyMatch(
                        call ->
                                call.method().equals("DELETE")
                                        && call.path()
                                                .equals("/api/v1/teams/2/members/porelo-bob"));
        assertThat((List<?>) f.project.teams.get(1L).get("members"))
                .anySatisfy(v -> assertThat(v).isEqualTo("stranger"));
        assertThat(new HostRecords(f.host).read().get("bob").locked()).isFalse();
    }

    @Test
    void admissionCreatesOnlyThePersonAndTaskGateIdentities() throws Exception {
        f.write(
                "/etc/porelo-host/forge.conf",
                f.read("/etc/porelo-host/forge.conf") + "agents=legacy\n");
        final var persons = new ArrayList<Object>((List<?>) f.answer.get("persons"));
        persons.add(FollowFixture.card("carol", 8));
        f.answer.put("persons", persons);
        final var members = new ArrayList<Object>((List<?>) f.project().get("members"));
        members.add(fields("login", "carol", "role", "developer", "locked", false));
        f.project().put("members", members);
        f.run();
        assertThat(f.project.users)
                .contains("carol", "porelo-carol")
                .doesNotContain("legacy-carol");
    }

    @Test
    void armingRecordsTheExistingHistoryAfterInstallingTheJudge() throws Exception {
        f.override =
                argv ->
                        argv.stream().anyMatch(v -> v.contains("custom_hooks_dir"))
                                ? new HostPrograms.Result(
                                        0, "repository code\n" + "a".repeat(40) + "\n")
                                : null;
        f.run();
        final String log = f.read("/var/lib/porelo-host/arrivals/alpha/code.jsonl");
        assertThat(log).contains("\"verdict\":\"migrated\"", "\"verdict\":\"armed\"");
        assertThat(f.commands)
                .anyMatch(
                        argv ->
                                argv.stream()
                                        .anyMatch(
                                                v ->
                                                        v.contains(
                                                                "/usr/local/libexec/porelo/pre-receive")));
    }
}
