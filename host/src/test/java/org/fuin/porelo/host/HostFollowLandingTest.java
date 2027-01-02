package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.HostJson.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** A follow without a token, over the landing that takes a repository with its carried read key. */
class HostFollowLandingTest {
    private static final String ONE = "https://forge.example.org/acme/one.git";
    private static final String TWO = "https://forge.example.org/acme/two.git";

    @TempDir Path directory;
    FollowFixture f;

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
        f.imported();
    }

    /** The project file names two more repositories, and the host carries a read key for each. */
    private void twoMoreCarried() throws Exception {
        f.project.landings("one", "two");
        f.centralEntry("one", ONE, 2);
        f.centralEntry("two", TWO, 3);
        f.verified.put(
                "repositories",
                fields(
                        "one",
                        fields("review", "required", "central", ONE),
                        "two",
                        fields("review", "required", "central", TWO)));
    }

    // Harm: a host that came back with its keys waits for a person's token it does not need.
    @Test
    void anImportedHostsFirstFollowEndsCarriedWithoutAToken() throws Exception {
        f.run();
        assertThat(f.item())
                .containsEntry("state", "carried")
                .containsEntry("migrated", true)
                .doesNotContainKey("migrate_refused");
        assertThat(f.project.repositories).containsOnlyKeys("alpha/code");
        final LandingForge code = f.landings.get("code");
        assertThat(LandingForge.refs(code.local))
                .as("central's branches and tags and nothing else")
                .isEqualTo(code.wanted())
                .contains("refs/heads/main", "refs/heads/task/one", "refs/tags/v1");
        assertThat(code.runs).as("workflow runs started").isZero();
        assertThat(f.project.centralCalls).as("calls that need a token").isEmpty();
        assertThat(f.pushConfigurations().getLast())
                .contains("repository code " + ProjectFixture.ADDRESS);
    }

    // Harm: work in a repository just taken is pushed unjudged, or its members cannot push it.
    @Test
    void namedRepositoriesAreTakenArmedAndInThePushConfigurationsInTheSamePass() throws Exception {
        twoMoreCarried();
        f.override = this::listing;
        f.run();
        assertThat(f.item()).containsEntry("state", "carried");
        assertThat(f.item().get("taken")).isEqualTo(List.of(ONE, TWO));
        for (String name : List.of("code", "one", "two")) {
            assertThat(f.read("/var/lib/porelo-host/arrivals/alpha/" + name + ".jsonl"))
                    .as("the record of %s", name)
                    .contains("\"verdict\":\"migrated\"", "\"verdict\":\"armed\"");
        }
        assertThat(f.pushConfigurations().getLast())
                .contains("repository one one " + ONE, "repository two two " + TWO);
    }

    // Harm: a key that central takes again is never tried, so the project waits for good.
    @Test
    void aLaterPassTakesWhatCentralRefusedBefore() throws Exception {
        f.centralRefuses("code");
        f.run();
        assertThat(f.item()).containsEntry("state", "waiting-for-token");
        assertThat(f.item().get("migrate_refused")).asString().endsWith("(exit 69)");
        assertThat(f.project.repositories).as("a refused key leaves nothing here").isEmpty();
        f.centralTakes("code");
        f.run();
        assertThat(f.item()).containsEntry("state", "carried").doesNotContainKey("migrate_refused");
    }

    // Harm: a repository somebody made under an imported name passes as central's from then on.
    @Test
    void aRepositoryMadeUnderAnImportedNameIsNotTaken() throws Exception {
        f.centralRefuses("code");
        f.run();
        final LandingForge code = f.landings.get("code");
        code.make();
        f.project.repositories.put("alpha/code", code.repository);
        code.acts.clear();
        final String manifest = FollowFixture.ORG + "read/projects/alpha/repositories.json";
        final String before = f.read(manifest);
        f.centralTakes("code");
        final Throwable refused = catchThrowable(f::run);
        assertThat(f.item()).containsEntry("state", "waiting-for-token");
        assertThat(f.item().get("migrate_refused"))
                .as("the pass ended with %s", refused)
                .asString()
                .endsWith("(exit 69)");
        assertThat(code.acts).as("neither the forge nor central is touched").isEmpty();
        assertThat(f.read(manifest)).isEqualTo(before);
    }

    // Harm: a large project starts over in every pass and is never taken whole.
    @Test
    void aPassWhoseTimeRunsOutKeepsWhatItTookAndTheNextGoesOn() throws Exception {
        twoMoreCarried();
        f.before =
                argv -> {
                    if (argv.stream().anyMatch(argument -> argument.contains("acme/two.git"))) {
                        f.now = f.now.plusSeconds(301);
                    }
                };
        assertThat(catchThrowable(f::run)).as("the pass had no time left").isNotNull();
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .containsEntry("migrated", true)
                .containsEntry("taken", List.of(ONE));
        final List<Number> totals = new ArrayList<>();
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")
                            && f.item().get("taking_total") instanceof Number total)
                        totals.add(total);
                };
        f.run();
        assertThat(totals)
                .as("the next pass counts only what is left")
                .isNotEmpty()
                .allSatisfy(total -> assertThat(total.intValue()).isEqualTo(1));
        assertThat(f.item())
                .containsEntry("state", "carried")
                .containsEntry("taken", List.of(ONE, TWO));
    }

    /**
     * Central delivers a repository so slowly that its fetch is stopped at the time it was given.
     */
    private void tooSlow(String repository) {
        f.before =
                argv -> {
                    if (argv.contains("clone")
                            && argv.stream().anyMatch(each -> each.endsWith(repository + ".git"))) {
                        f.now = f.now.plus(f.timeouts.getLast());
                        throw new IOException("git", new TimeoutException());
                    }
                };
    }

    // Harm: somebody taken out of a project keeps the rights as long as a repository lands slowly.
    @Test
    void aFetchThatOutlastsThePassKeepsNobodysRightsAlive() throws Exception {
        f.run();
        final List<?> developers =
                (List<?>)
                        f.project.teams.values().stream()
                                .filter(team -> "developers".equals(team.get("name")))
                                .findFirst()
                                .orElseThrow()
                                .get("members");
        assertThat(developers.toString()).contains("charlie");
        final LandingForge code = f.landings.get("code");
        code.lose();
        f.project.repositories.clear();
        final Map<String, Object> item = f.item();
        item.put("migrated", false);
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(Map.of("alpha", item)));
        ((List<?>) f.project().get("members"))
                .removeIf(member -> "charlie".equals(HostJson.object(member).get("login")));
        f.next("b");
        f.commands.clear();
        f.before =
                argv -> {
                    if (argv.contains("clone")
                            && argv.stream().anyMatch(each -> each.endsWith("acme/code.git"))) {
                        f.now = f.now.plusSeconds(301);
                    }
                };
        final Throwable ended = catchThrowable(f::run);
        assertThat(f.commands).as("the slow fetch ran").anyMatch(argv -> argv.contains("clone"));
        assertThat(developers.toString())
                .as("the team after one pass, which ended with %s", ended)
                .doesNotContain("charlie");
        assertThat(f.commands)
                .as("the push configuration is taken from charlie")
                .anyMatch(
                        argv ->
                                argv.toString().contains("rm -f ")
                                        && argv.toString().contains("/push/")
                                        && argv.toString().contains("charlie"));
    }

    // Harm: one large repository keeps every other from landing, and the pass from its end.
    @Test
    void aRepositoryTooSlowForItsShareLeavesTheOthersAndTheRestOfThePassTheirTime()
            throws Exception {
        twoMoreCarried();
        f.override = this::listing;
        tooSlow("acme/one");
        f.run();
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .containsEntry("taken", List.of(TWO));
        assertThat(f.item().get("why"))
                .asString()
                .contains(
                        "one did not come from central within the follow's time",
                        "`porelo-host project migrate alpha`",
                        "10 minutes")
                .doesNotContain("IOException");
        assertThat(f.read("/var/lib/porelo-host/arrivals/alpha/two.jsonl"))
                .contains("\"verdict\":\"armed\"");
        assertThat(f.pushConfigurations().getLast())
                .contains("repository two two " + TWO)
                .doesNotContain("repository one ");
        assertThat(
                        Instant.parse(
                                (String)
                                        f.json(FollowFixture.ORG + "central/alpha.json")
                                                .get("read_at")))
                .as("central is measured after the landings")
                .isAfterOrEqualTo(f.now.truncatedTo(ChronoUnit.SECONDS));
    }

    // Harm: one project's large repository keeps the next project's signed file unread for good.
    @Test
    void aSlowLandingDoesNotUseUpTheNextProjectsRead() throws Exception {
        twoMoreCarried();
        f.centralRefuses("one");
        f.run();
        f.centralTakes("one");
        final var applied = f.applied();
        applied.put("projects", List.of(f.project(), FollowFixture.project("beta")));
        final Map<String, Object> progress = new LinkedHashMap<>(f.progress());
        progress.put("beta", fields("state", "carried", "migrated", true));
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(progress));
        f.before =
                argv -> {
                    if (argv.contains("clone")
                            && argv.stream().anyMatch(each -> each.endsWith("acme/one.git"))) {
                        f.now = f.now.plusSeconds(70);
                    }
                };
        final var projects =
                new FollowProjects(
                        f.context(),
                        (origin, token) -> {
                            throw new AssertionError("a landing needs no token");
                        },
                        () -> HostJson.object(f.progress()));
        catchThrowable(() -> projects.repositories(HostJson.object(applied), new byte[0]));
        assertThat(f.item()).containsEntry("taken", List.of(ONE, TWO));
        assertThat(HostJson.object(f.progress().get("beta")).get("file_refused"))
                .asString()
                .startsWith("the project file:")
                .doesNotContain("no time left");
    }

    // Harm: the project's own repository is late, and its members read the name of a Java class.
    @Test
    void anOwnRepositoryTooSlowSaysSoAndHowAPersonBringsIt() throws Exception {
        tooSlow("acme/code");
        f.run();
        assertThat(f.item()).containsEntry("state", "waiting-for-token");
        assertThat(f.item().get("why"))
                .asString()
                .startsWith("code did not come from central within the follow's time")
                .contains("`porelo-host project migrate alpha`")
                .doesNotContain("IOException");
    }

    // Harm: a half-landed repository is armed and handed to the members as if it were whole.
    @Test
    void aRepositoryItCouldNotDeleteStaysOutOfUseAndItsWordsStand() throws Exception {
        twoMoreCarried();
        f.override = this::listing;
        final LandingForge two = f.landings.get("two");
        two.refused = "push";
        two.onAct =
                act -> {
                    if (act.equals("delete")) two.refused = "delete";
                };
        f.run();
        assertThat(f.item().get("why"))
                .asString()
                .contains("two: ", "alpha/two stays unfinished on the local forge");
        assertThat(two.stands).startsWith("landing-");
        assertThat(two.acts).as("no member may merge into it").noneMatch(a -> a.startsWith("rule"));
        f.run();
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .containsEntry("taken", List.of(ONE));
        assertThat(f.item().get("why")).asString().contains("two: ", "(exit 69)");
        assertThat(f.path("/var/lib/porelo-host/arrivals/alpha/two.jsonl")).doesNotExist();
        assertThat(f.pushConfigurations())
                .isNotEmpty()
                .allSatisfy(text -> assertThat(text).doesNotContain("repository two "));
    }

    /** Repository two stays unfinished, moved to where it is deleted, of a forge that answers. */
    private LandingForge twoUnfinished() throws Exception {
        final LandingForge two = twoBrokenOff("push", "delete", "delete");
        assertThat(two.stands).as("no member has one named two").startsWith("landing-");
        return two;
    }

    /**
     * Repository two's landing breaks off: the forge refuses one act, then from the moment of
     * another one a second, and answers again after the run.
     */
    private LandingForge twoBrokenOff(String first, String from, String then) throws Exception {
        twoMoreCarried();
        final LandingForge two = f.landings.get("two");
        two.refused = first;
        final int[] refusals = {0};
        two.onAct =
                act -> {
                    if (act.equals(from)) {
                        two.refused = then;
                    } else if (act.equals(two.refused) && refusals[0]++ > 0) {
                        // The follow sets main's rule after the landing too.
                        two.refused = "";
                    }
                };
        f.run();
        two.onAct = act -> {};
        two.refused = "";
        assertThat(two.record()).as("the landing of two broke off").exists();
        assertThat(two.repository).as("the forge holds two").isNotNull();
        return two;
    }

    // Harm: a repository the card no longer names stays on the host, and no follow names it.
    @Test
    void anUnfinishedLandingTheCardDroppedIsTakenOff() throws Exception {
        final LandingForge two = twoUnfinished();
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.project.repositories).containsOnlyKeys("alpha/code", "alpha/one");
        assertThat(two.record()).doesNotExist();
        assertThat(two.repository).as("nothing of two stays on the forge").isNull();
        assertThat(f.item()).containsEntry("state", "carried").containsEntry("taken", List.of(ONE));
    }

    // Harm: a repository whose row lost its central address before the card dropped it stays.
    @Test
    void anUnfinishedLandingWhoseRowNamesNoCentralIsTakenOff() throws Exception {
        final LandingForge two = twoUnfinished();
        f.project().put("repositories", List.of("one"));
        f.verified.put(
                "repositories",
                fields(
                        "one",
                        fields("review", "required", "central", ONE),
                        "two",
                        fields("review", "required", "central", null)));
        final var item = f.item();
        item.remove("file");
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(Map.of("alpha", item)));
        f.run();
        assertThat(f.project.repositories).containsOnlyKeys("alpha/code", "alpha/one");
        assertThat(two.record()).doesNotExist();
        assertThat(two.repository).as("nothing of two stays on the forge").isNull();
    }

    // Harm: work that is nowhere else goes with the copy of a landing that broke off.
    @Test
    void anUnfinishedLandingWithCommitsCentralLacksIsHeldAndNamed() throws Exception {
        final LandingForge two = twoBrokenOff("", "transfer", "rule false");
        assertThat(two.membersReach()).as("the project has two already").isTrue();
        f.project().put("repositories", List.of("one"));
        f.project.localCommits = "9".repeat(40) + "\n";
        f.run();
        assertThat(two.repository).isNotNull();
        assertThat(two.record()).exists();
        assertThat(f.item().get("why"))
                .asString()
                .contains("two: held on this host: alpha has unpushed commits in two");
    }

    // Harm: a repository that left card and project file alike stays on the host for good.
    @Test
    void anUnfinishedLandingTheProjectFileDroppedTooIsTakenOff() throws Exception {
        final LandingForge two = twoUnfinished();
        f.project().put("repositories", List.of("one", "renamed"));
        f.verified.put("repositories", fields("one", fields("review", "required", "central", ONE)));
        final var item = f.item();
        item.remove("file");
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(Map.of("alpha", item)));
        f.run();
        assertThat(HostJson.object(f.item().get("file")).get("repositories"))
                .as("the project file read names one alone")
                .asString()
                .doesNotContain("two");
        assertThat(two.repository).as("the card's unknown name may mean it").isNotNull();
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.project.repositories).containsOnlyKeys("alpha/code", "alpha/one");
        assertThat(two.record()).doesNotExist();
        assertThat(two.repository).as("nothing of two stays on the forge").isNull();
    }

    /** The arming over the real repositories: the whole history, or what it is asked to list. */
    private HostPrograms.Result listing(List<String> argv) {
        final int script =
                java.util.stream.IntStream.range(0, argv.size())
                        .filter(index -> argv.get(index).contains("custom_hooks_dir"))
                        .findFirst()
                        .orElse(-1);
        if (script < 0) {
            return null;
        }
        final String owner = argv.get(script + 2);
        final List<String> arguments = argv.subList(script + 3, argv.size());
        final boolean only = !arguments.isEmpty() && arguments.getFirst().startsWith("=");
        final StringBuilder text = new StringBuilder();
        f.landings.forEach(
                (_, landing) -> {
                    final String name = ProjectReadKeys.lower(landing.stands);
                    if (!landing.owner.equals(owner)
                            || (only
                                    ? !arguments.getFirst().equals("=" + name)
                                    : arguments.contains(name) || arguments.contains("!" + name))) {
                        return;
                    }
                    final List<String> list = new ArrayList<>(List.of("rev-list"));
                    list.addAll(only ? f.inputs.getLast().lines().toList() : List.of("--all"));
                    try {
                        text.append("repository ").append(name).append("\n");
                        text.append(ProjectTestGit.git(landing.local, list.toArray(String[]::new)))
                                .append("\n");
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                });
        return new HostPrograms.Result(0, text.toString());
    }

    // Harm: a push that came before the arming counts as settled history and is never judged.
    @Test
    void aBranchPushedRightAfterTheLandingIsNotListedAsMigrated() throws Exception {
        f.override = this::listing;
        final LandingForge code = f.landings.get("code");
        final List<String> pushed = new ArrayList<>();
        code.onAct =
                act -> {
                    if (act.equals("transfer")) {
                        try {
                            pushed.add(
                                    HostProjectCentralCheckTest.commit(
                                            code.local, "refs/heads/task/two", null));
                        } catch (Exception ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        f.run();
        assertThat(f.item()).containsEntry("state", "carried");
        assertThat(f.read("/var/lib/porelo-host/arrivals/alpha/code.jsonl"))
                .contains("\"verdict\":\"armed\"")
                .contains(ProjectTestGit.git(code.central, "rev-parse", "refs/heads/main"))
                .contains(ProjectTestGit.git(code.central, "rev-parse", "refs/heads/task/one"))
                .doesNotContain(pushed);
    }

    // Harm: a repository with a long history or many branches can never be armed, so never lands.
    @Test
    void aRepositoryOfManyCommitsAndRefsIsArmed() throws Exception {
        final List<String> refs =
                java.util.stream.IntStream.range(0, 60_000).mapToObj("%040x"::formatted).toList();
        final List<String> commits = refs.subList(0, 30_000);
        f.override =
                argv ->
                        argv.stream().anyMatch(argument -> argument.contains("custom_hooks_dir"))
                                ? new HostPrograms.Result(
                                        0, "repository code\n" + String.join("\n", commits) + "\n")
                                : null;
        final var place = new ProjectLanding.Place("forge", "alpha", "code");
        new FollowPushes(f.context()).arm(place, place, refs);
        assertThat(f.read("/var/lib/porelo-host/arrivals/alpha/code.jsonl").lines())
                .as("every commit and the arming")
                .hasSize(30_001);
        assertThat(f.commands.getLast().stream().mapToInt(String::length).sum())
                .as("a command line holds 2 MiB at most, these objects are more")
                .isLessThan(100_000);
        assertThat(f.inputs.getLast().lines().toList()).containsExactlyElementsOf(refs);
    }

    // Harm: a follow killed after a take-off never lands that repository again.
    @Test
    void eachTakeOffIsWrittenDownBeforeTheNext() throws Exception {
        twoMoreCarried();
        f.run();
        final List<Object> taken = new ArrayList<>();
        f.landings.get("two").onAct =
                act -> {
                    if (act.equals("delete")) taken.add(f.item().get("taken"));
                };
        f.project().put("repositories", List.of("none"));
        f.run();
        assertThat(f.project.repositories).containsOnlyKeys("alpha/code");
        assertThat(taken).containsExactly(List.of(TWO));
    }

    // Harm: a repository the card names again stays away, since its key's entry says taken off.
    @Test
    void aRepositoryTakenOffLandsAgainOnceTheCardNamesIt() throws Exception {
        twoMoreCarried();
        f.run();
        f.project().put("repositories", List.of("one"));
        f.run();
        final String manifest = FollowFixture.ORG + "read/projects/alpha/repositories.json";
        assertThat(f.read(manifest)).contains("taken_off");
        assertThat(f.project.repositories).doesNotContainKey("alpha/two");
        f.project().put("repositories", List.of("one", "two"));
        f.run();
        assertThat(f.item())
                .containsEntry("state", "carried")
                .containsEntry("taken", List.of(ONE, TWO));
        final LandingForge two = f.landings.get("two");
        assertThat(LandingForge.refs(two.local)).isEqualTo(two.wanted());
        assertThat(f.read(manifest)).contains(TWO).doesNotContain("taken_off");
        assertThat(f.pushConfigurations().getLast()).contains("repository two two " + TWO);
    }

    // Harm: a repository taken without a token can never be taken off again.
    @Test
    void aCarriedRepositoryIsTakenOffAndItsProjectRemovedWithoutAToken() throws Exception {
        twoMoreCarried();
        f.run();
        f.project().put("repositories", List.of("one"));
        f.run();
        assertThat(f.project.repositories).containsOnlyKeys("alpha/code", "alpha/one");
        assertThat(f.pushConfigurations().getLast()).doesNotContain("repository two ");
        f.answer.put("projects", List.of());
        f.run();
        assertThat(f.progress()).doesNotContainKey("alpha");
        assertThat(f.path("/etc/porelo-host/projects/alpha.conf")).doesNotExist();
    }

    // Harm: a take-off by hand was killed, and no member can push to the repository any more.
    @Test
    void aFollowOpensWhatAKilledRunLeftClosedAndNotWhatAnAdministratorArchived() throws Exception {
        twoMoreCarried();
        f.run();
        for (String name : List.of("one", "two")) {
            f.landings.get(name).repository.put("archived", true);
        }
        final String record = FollowFixture.ORG + "read/projects/alpha/.closed-one";
        f.write(record, f.landings.get("one").repository.get("id") + "\n");
        f.run();
        assertThat(f.landings.get("one").repository).containsEntry("archived", false);
        assertThat(f.landings.get("two").repository).containsEntry("archived", true);
        assertThat(f.path(record)).doesNotExist();
    }

    // Harm: members' pushes are refused for as long as central does not answer.
    @Test
    void aFollowOpensWhatAKilledRunLeftClosedWhileCentralDoesNotAnswer() throws Exception {
        f.run();
        final var code = f.landings.get("code").repository;
        code.put("archived", true);
        final String record = FollowFixture.ORG + "read/projects/alpha/.closed-code";
        f.write(record, code.get("id") + "\n");
        f.fetchCode = 69;
        f.fetchErrors = "the organization cannot be reached";
        assertThatThrownBy(f::run).hasMessageContaining("cannot be reached");
        assertThat(code).containsEntry("archived", false);
        assertThat(f.path(record)).doesNotExist();
    }

    // Harm: one record that does not read stops every follow, or nobody hears of it.
    @Test
    void aFollowGoesOnPastARecordItCannotReadAndNamesIt() throws Exception {
        twoMoreCarried();
        final String record = FollowFixture.ORG + "read/projects/alpha/.closed-other";
        f.write(record, "");
        assertThatThrownBy(f::run)
                .hasMessageContaining("the organization is taken")
                .hasMessageContaining(".closed-other");
        assertThat(f.read(FollowFixture.ORG + "applied.json")).as("it was taken").contains("alpha");
        f.fetchCode = 69;
        f.fetchErrors = "the organization cannot be reached";
        final int before = f.journal.toString().length();
        assertThatThrownBy(f::run).hasMessageContaining("cannot be reached");
        assertThat(f.journal.toString().substring(before)).contains(".closed-other");
    }
}
