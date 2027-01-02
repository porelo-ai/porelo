package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.host.ProjectFixture.Answer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A carried repository lands with its read key alone, whole or not at all. */
class ProjectLandingTest {
    private static final List<String> WHOLE =
            List.of(
                    "fetch",
                    "make",
                    "actions false",
                    "push",
                    "pushed",
                    "rule false",
                    "arm",
                    "settings",
                    "actions true",
                    "name",
                    "transfer",
                    "rule false");

    private static final String FILLING = "landing-00000000000000bb";

    @TempDir Path root;
    ProjectFixture host;
    LandingForge forge;

    @BeforeEach
    void start() throws Exception {
        host = new ProjectFixture(root);
        forge = new LandingForge(host);
    }

    @AfterEach
    void nothingIsLeftBehind() throws Exception {
        assertThat(forge.tokens.values())
                .as("no token of a landing outlives it, however it ended")
                .noneMatch(
                        name ->
                                name.startsWith("porelo-host-landing")
                                        || name.startsWith("porelo-host-forge-project-"));
        assertThat(host.commands.toString())
                .as("no command line names a token")
                .doesNotContain(
                        LandingForge.PUSH_TOKEN,
                        Base64.getEncoder()
                                .encodeToString(
                                        ("porelo-admin:" + LandingForge.PUSH_TOKEN)
                                                .getBytes(StandardCharsets.UTF_8)));
        ProjectFixture.nothingFetchedStays(host.files);
        assertThat(forge.runs).as("no workflow run started").isZero();
        host.close();
    }

    private Answer migrate(String address, String token) {
        final Answer answer =
                host.runInput(
                        "migrate",
                        Json.write(ProjectRecords.object("address", address, "token", token)),
                        "alpha");
        assertThat(answer.out() + answer.err())
                .as("no answer names the push's token")
                .doesNotContain(LandingForge.PUSH_TOKEN);
        return answer;
    }

    private Answer migrateWithToken() {
        return migrate(ProjectFixture.ADDRESS, ProjectFixture.CENTRAL_TOKEN);
    }

    private Answer land() {
        final Answer answer = migrate(ProjectFixture.ADDRESS, null);
        assertThat(host.centralCalls).as("central's API is asked nothing").isEmpty();
        return answer;
    }

    private boolean unfinished() throws Exception {
        return ProjectLanding.unfinished(host.files, "alpha", "Code");
    }

    private void landed(Answer answer) throws Exception {
        assertThat(answer.code()).as(answer.err()).isZero();
        whole(forge);
        assertThat(unfinished()).as("the record ended with the landing").isFalse();
    }

    private static void whole(LandingForge forge) throws Exception {
        assertThat(forge.membersReach()).as("the project has it").isTrue();
        assertThat(LandingForge.refs(forge.local))
                .as("every branch and tag central holds and nothing else")
                .isEqualTo(forge.wanted());
        assertThat(forge.repository)
                .containsEntry("has_actions", true)
                .containsEntry("default_merge_style", "fast-forward-only");
        assertThat(forge.rule)
                .containsEntry("enable_push", false)
                .containsEntry("push_whitelist_usernames", List.of())
                .containsEntry(
                        "merge_whitelist_teams",
                        ProjectMigration.rule().get("merge_whitelist_teams"));
        assertThat(forge.armed).as("every push meets the judge").isNotNull();
    }

    private void markTakenOff() throws Exception {
        final String manifest = Files.readString(host.manifest());
        Files.writeString(
                host.manifest(),
                manifest.replace("\"key_id\":1", "\"key_id\":1,\"taken_off\":true"));
        assertThat(takenOff()).isTrue();
    }

    private boolean takenOff() throws Exception {
        final var entries = (List<?>) HostJson.parse(Files.readString(host.manifest()));
        assertThat(entries).hasSize(1);
        return ((Map<?, ?>) entries.getFirst()).containsKey("taken_off");
    }

    private void nothingWasMade() throws Exception {
        host.noMutation();
        assertThat(forge.repository).as("no repository was made").isNull();
        assertThat(unfinished()).as("no landing began").isFalse();
    }

    private void foreign() {
        try {
            HostProjectCentralCheckTest.commit(forge.local, "refs/heads/foreign", null);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    // Harm: main is open to others, or a workflow runs, while the repository is filled.
    @Test
    void aCarriedRepositoryLandsInTheOrderThatKeepsMainClosedAndActionsOff() throws Exception {
        forge.onAct =
                act -> {
                    if (act.equals("make")) {
                        assertThat(Files.exists(forge.record()))
                                .as("the record stands before the repository does")
                                .isTrue();
                    }
                };
        landed(land());
        assertThat(forge.acts).containsExactlyElementsOf(WHOLE);
        assertThat(forge.armed)
                .as("the history settled at the arming is what central's refs reach")
                .containsExactlyInAnyOrderElementsOf(
                        forge.wanted().lines().map(line -> line.split(" ")[0]).toList());
        assertThat(LandingForge.refs(forge.local))
                .as("branches and tags land, a pull request's head and notes do not")
                .contains("refs/heads/main", "refs/heads/task/one", "refs/tags/v1")
                .doesNotContain("refs/pull", "refs/notes");
    }

    // Harm: a member's push before the next follow is never judged.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTokenMigrationArmsBeforeItOpensTheRepository(boolean firstOne) throws Exception {
        if (firstOne) {
            Files.writeString(host.manifest(), "[]");
        }
        landed(migrateWithToken());
        assertThat(forge.acts).containsExactlyElementsOf(WHOLE);
        assertThat(takenOff()).isFalse();
    }

    // Harm: a migration broken off can be neither repeated nor undone.
    @ParameterizedTest
    @CsvSource({"token", "no token", "take off"})
    void aTokenMigrationThatDiedAfterTheMakingIsFinishedByTheNext(String next) throws Exception {
        markTakenOff();
        forge.endsAfter = "make";
        assertThatThrownBy(this::migrateWithToken).isInstanceOf(LandingForge.Ended.class);
        forge.nextRun();
        assertThat(forge.repository).as("the forge made it").isNotNull();
        if (next.equals("take off")) {
            final Answer off = host.off(null);
            assertThat(off.code()).as(off.err()).isZero();
            assertThat(forge.repository).isNull();
            assertThat(unfinished()).isFalse();
            return;
        }
        host.centralCalls.clear();
        landed(next.equals("token") ? migrateWithToken() : land());
        assertThat(takenOff()).isFalse();
    }

    // Harm: the entry says that a repository is here which no run ever made.
    @Test
    void aFirstTokenMigrationThatCentralRefusesLeavesAnEntryThatClaimsNothing() throws Exception {
        Files.writeString(host.manifest(), "[]");
        forge.centralAnswer =
                new HostPrograms.Result(128, "", "git@x: Permission denied (publickey).\n");
        final Answer answer = migrateWithToken();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("refused the project's read key");
        nothingWasMade();
        assertThat(takenOff()).as("the key stands, the repository is not here").isTrue();
        forge.centralAnswer = null;
        landed(migrateWithToken());
        assertThat(takenOff()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "git@forge.example.org: Permission denied (publickey). | refused the project's read key",
                "ssh: connect to host forge.example.org port 22: timed out | did not answer",
                "fatal: fsck error in packed object | failed (git exit 128)",
                // Central can send these words itself; only the host's own git is believed.
                "fatal: write error: File too large | failed (git exit 128)"
            })
    void aCentralThatGivesNothingCreatesNothingAndSaysWhy(String said, String why)
            throws Exception {
        forge.centralAnswer =
                new HostPrograms.Result(
                        128, "", said + "\r\nfatal: Could not read from remote repository.\n");
        final Answer answer = land();
        assertThat(answer.code()).isEqualTo(69);
        assertThat(answer.err())
                .as("the refusal is the host's own words")
                .contains(why)
                .doesNotContain("fatal", "publickey", "port 22");
        nothingWasMade();
    }

    // Harm: a central that sends without end fills the host's disk.
    @Test
    void aFetchLargerThanItsBoundIsEndedAndNamed() throws Exception {
        ProjectTestGit.large(forge.central, "refs/heads/main", 300_000);
        host.fetchBound(100_000);
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        ProjectFixture.endedAtItsBound(answer.err(), "code", "0.0001 GB");
        nothingWasMade();
        host.fetchBound(1_000_000);
        landed(land());
    }

    // Harm: a central that lists refs without end fills the host's disk with a file for each.
    @Test
    void theRefsOfAFetchLieInOneFile() throws Exception {
        final List<Path> copies = new java.util.ArrayList<>();
        final List<Path> loose = new java.util.ArrayList<>();
        forge.onAct =
                act -> {
                    if (act.equals("make")) {
                        try (var files = Files.walk(host.files.at(ProjectScratch.PARENT))) {
                            for (Path each : files.filter(Files::isRegularFile).toList()) {
                                if (each.endsWith("central.git/packed-refs")) {
                                    copies.add(each);
                                }
                                if (each.toString().contains("central.git/refs/")) {
                                    loose.add(each);
                                }
                            }
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        landed(land());
        assertThat(loose).as("the bound on one file holds the refs too").isEmpty();
        assertThat(copies).as("the copy was looked at").hasSize(1);
    }

    // Harm: the local forge and the landing's record take a file and a line for each ref.
    @Test
    void aCentralWithMoreRefsThanAHostTakesIsRefusedBeforeAnythingIsMade() throws Exception {
        ProjectTestGit.branches(
                forge.central, ProjectTestGit.git(forge.central, "rev-parse", "main"), 500_000);
        ProjectFixture.tooManyRefs(land(), "code");
        nothingWasMade();
    }

    // Harm: the look for unpushed commits takes a central without end for an answer.
    @Test
    void aMirrorWithMoreRefsThanAHostTakesKeepsTheRepository() throws Exception {
        landed(land());
        ProjectTestGit.branches(
                forge.central, ProjectTestGit.git(forge.central, "rev-parse", "main"), 500_000);
        ProjectFixture.tooManyRefs(host.off(null), "code");
        assertThat(forge.repository).as("nothing is taken off unread").isNotNull();
    }

    // Harm: the look for unpushed commits fills the disk, or a fetch cut short passes as central.
    @Test
    void aMirrorLargerThanItsBoundKeepsTheRepository() throws Exception {
        landed(land());
        ProjectTestGit.large(forge.central, "refs/heads/main", 300_000);
        host.fetchBound(100_000);
        final Answer refused = host.off(null);
        assertThat(refused.code()).as(refused.err()).isEqualTo(69);
        ProjectFixture.endedAtItsBound(refused.err(), "code", "0.0001 GB");
        assertThat(forge.repository).as("nothing is taken off unread").isNotNull();
        host.fetchBound(1_000_000);
        final Answer off = host.off(null);
        assertThat(off.code()).as(off.err()).isZero();
    }

    // Harm: a repository nobody confirmed a key for, or another one, is taken into the project.
    @ParameterizedTest
    @CsvSource({
        "no entry, 69, no read key",
        "key_id 0, 69, no read key",
        "address, 65, address differs",
        "origin, 65, differs from the organization",
        "key, 69, is missing",
        "known_hosts, 69, is missing"
    })
    void whatTheHostDoesNotCarryIsNotAskedOfCentral(String defect, int code, String why)
            throws Exception {
        final String manifest = Files.readString(host.manifest());
        String address = ProjectFixture.ADDRESS;
        switch (defect) {
            case "no entry" -> Files.writeString(host.manifest(), "[]");
            case "key_id 0" ->
                    Files.writeString(
                            host.manifest(), manifest.replace("\"key_id\":1", "\"key_id\":0"));
            case "address" -> address = "https://forge.example.org/elsewhere/code.git";
            case "origin" -> address = "https://elsewhere.example.org/acme/code.git";
            case "key" -> Files.delete(host.keyPath());
            default -> Files.delete(host.files.at("/etc/porelo-host/organization/known_hosts"));
        }
        final Answer answer = migrate(address, null);
        assertThat(answer.code()).as(answer.err()).isEqualTo(code);
        assertThat(answer.err()).contains(why);
        assertThat(forge.acts).as("central is not asked").isEmpty();
        nothingWasMade();
    }

    // Harm: half a repository stays and is taken for a whole one.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "actions false",
                "push",
                "rule false",
                "arm",
                "settings",
                "actions true",
                "name"
            })
    void aFailedLandingDeletesWhatItMade(String refused) throws Exception {
        forge.refused = refused;
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(forge.acts).endsWith("delete");
        assertThat(forge.repository).isNull();
        assertThat(unfinished()).isFalse();
        forge.refused = "";
        landed(land());
    }

    // Harm: what the forge will not move to where it may be deleted is forgotten there.
    @Test
    void aRepositoryThatCannotBeMovedIsNamedAndTakenByTheNextRun() throws Exception {
        forge.refused = "transfer";
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("alpha/code stays unfinished", "HTTP 500");
        assertThat(forge.membersReach()).isFalse();
        assertThat(forge.stands).as("its final name is free again").startsWith("landing-");
        assertThat(unfinished()).isTrue();
        forge.refused = "";
        landed(land());
    }

    @Test
    void aRepositoryThatCannotBeDeletedIsNamedAndTakenByTheNextRun() throws Exception {
        forge.refused = "push";
        forge.onAct =
                act -> {
                    if (act.equals("delete")) {
                        forge.refused = "delete";
                    }
                };
        final Answer answer = land();
        assertThat(answer.code()).isEqualTo(69);
        assertThat(answer.err())
                .contains(
                        "did not take the push",
                        "(git exit 1): ! [remote rejected] main -> main (pre-receive hook declined)",
                        "alpha/code stays unfinished",
                        "HTTP 500");
        assertThat(unfinished()).isTrue();
        forge.refused = "";
        forge.onAct = act -> {};
        landed(land());
    }

    /** One more repository on the host, which another landing or somebody else has there. */
    private LandingForge another(String project, String group) throws Exception {
        final LandingForge other = new LandingForge(host, project, group, "code", 3012);
        LandingForge.share(host, forge, other);
        return other;
    }

    // Harm: a repository somebody else made under that name is deleted or taken for central's.
    @Test
    void aRepositoryMadeByAnotherMeanwhileIsKept() throws Exception {
        final LandingForge other = another("alpha", "elsewhere");
        forge.onAct =
                act -> {
                    if (act.equals("transfer") && other.repository == null) {
                        try {
                            other.make();
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(65);
        assertThat(other.repository).isNotNull();
        assertThat(other.acts).isEmpty();
        assertThat(forge.repository).as("the landing's own is gone").isNull();
        assertThat(unfinished()).isFalse();
    }

    // Harm: another repository under the landing's name is settled, or deleted with its work.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anotherRepositoryUnderTheNameIsNeitherFinishedNorDeleted(boolean own) throws Exception {
        final LandingForge other = another("alpha", "elsewhere");
        if (own) {
            forge.unfinished("refs/heads/main");
        } else {
            forge.recorded(FILLING, 99, forge.wanted());
        }
        other.make();
        HostProjectCentralCheckTest.commit(other.local, "refs/heads/main", null);
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("alpha/code is not the repository");
        assertThat(other.acts).isEmpty();
        assertThat(other.repository).isNotNull();
        assertThat(forge.acts).isEmpty();
        assertThat(unfinished()).isTrue();
    }

    // Harm: the project gets a repository that holds something central never had.
    @Test
    void aRepositoryWithOtherRefsThanTheFetchedOnesIsNotHandedOver() throws Exception {
        forge.onAct =
                act -> {
                    if (act.equals("pushed")) {
                        foreign();
                    }
                };
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("the refs of alpha/code are not the ones fetched");
        assertThat(forge.acts)
                .doesNotContain("arm", "name")
                .endsWith("archive", "transfer", "delete");
        assertThat(unfinished()).isFalse();
    }

    // Harm: a member's branch that came before the arming is never judged.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aMemberCannotPushBeforeTheRepositoryIsArmed(boolean withToken) throws Exception {
        forge.between =
                () ->
                        assertThat(forge.membersReach() && forge.armed == null)
                                .as("a member's push after %s is taken unjudged", forge.acts)
                                .isFalse();
        landed(withToken ? migrateWithToken() : land());
        assertThat(forge.exchanges).as("the member tried").isGreaterThan(20);
    }

    /** Every file of a project and of the forge that a landing leaves, for a comparison. */
    private String left(LandingForge of) throws Exception {
        final Map<String, Object> repository = new java.util.TreeMap<>(of.repository);
        repository.remove("id");
        return LandingForge.refs(of.local)
                + repository
                + new java.util.TreeMap<>(of.rule)
                + of.armed
                + of.owner
                + "/"
                + of.stands;
    }

    private LandingForge beta() throws Exception {
        final LandingForge beta = another("beta", "elsewhere");
        final Path alpha = host.manifest().getParent();
        host.directories("/etc/porelo-host/organization/read/projects/beta");
        final Path keys = alpha.resolveSibling("beta");
        try (var files = Files.list(alpha)) {
            for (Path file : files.toList()) {
                Files.copy(
                        file,
                        keys.resolve(file.getFileName()),
                        java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        Files.writeString(
                keys.resolve("repositories.json"),
                Files.readString(host.manifest()).replace("/acme/code", "/elsewhere/code"));
        final Path conf = host.files.at("/etc/porelo-host/projects/alpha.conf");
        final Path copied =
                Files.copy(
                        conf,
                        conf.resolveSibling("beta.conf"),
                        java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        Files.writeString(copied, Files.readString(conf).replace("alpha", "beta"));
        return beta;
    }

    private void betaLands(LandingForge beta) throws Exception {
        final Answer answer =
                host.runInput(
                        "migrate",
                        Json.write(
                                ProjectRecords.object(
                                        "address",
                                        "https://forge.example.org/elsewhere/code.git",
                                        "token",
                                        null)),
                        "beta");
        assertThat(answer.code()).as("beta after %s: %s", forge.acts, answer.err()).isZero();
        whole(beta);
    }

    // Harm: one project's landing that died keeps every other project from a repository of the
    // name.
    @Test
    void twoProjectsLandARepositoryOfOneName() throws Exception {
        final LandingForge beta = beta();
        for (String after : List.of("make", "push", "arm", "actions true", "name", "transfer")) {
            forge.endsAfter = after;
            assertThatThrownBy(this::land).as(after).isInstanceOf(LandingForge.Ended.class);
            forge.nextRun();
            betaLands(beta);
            landed(land());
            forge.lose();
            beta.lose();
            forge.nextRun();
        }
    }

    // Harm: somebody's repository in the administrator's account is renamed or deleted.
    @Test
    void aRepositoryNoRecordNamesStaysInTheAdministratorsAccount() throws Exception {
        final LandingForge other = another("beta", "elsewhere");
        other.make("porelo-admin", "code");
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("porelo-admin/code, which no migration made");
        assertThat(other.acts).isEmpty();
        assertThat(other.repository).isNotNull();
        assertThat(forge.repository).isNull();
    }

    // Harm: a landing ended between two calls leaves something that no later command clears up.
    @ParameterizedTest
    @CsvSource({
        "false, next run",
        "true, next run",
        "false, another project",
        "true, another project",
        "false, take off",
        "true, take off",
        "false, remove",
        "true, remove"
    })
    void aLandingEndedAtAnyCallIsFinishedOrCleared(boolean withToken, String then)
            throws Exception {
        final LandingForge beta = then.equals("another project") ? beta() : null;
        if (withToken) {
            Files.writeString(host.manifest(), "[]");
        }
        final Path keys = host.manifest().getParent();
        if (withToken) {
            // A first migration makes the key itself, after it wrote the entry.
            Files.delete(keys.resolve("code"));
            Files.delete(keys.resolve("code.pub"));
        }
        final Path kept = Files.createDirectory(root.resolve("kept"));
        copy(keys, kept);
        host.onCentral = forge::central;
        landed(migrateWith(withToken));
        final int calls = forge.exchanges;
        final String entry = entry();
        final String whole = left(forge);
        assertThat(calls).isGreaterThan(20);
        String state = "";
        int states = 0;
        for (int call = 1; call <= calls; call++) {
            for (boolean happens : List.of(false, true)) {
                forge.lose();
                forge.nextRun();
                host.centralKeys.clear();
                copy(kept, keys);
                forge.endsAt = call;
                forge.endHappens = happens;
                assertThatThrownBy(() -> migrateWith(withToken))
                        .as("call %s of %s", call, calls)
                        .isInstanceOf(LandingForge.Ended.class);
                final String ended =
                        forge.acts
                                + entry()
                                + (unfinished()
                                        ? Files.readString(forge.record())
                                                .lines()
                                                .limit(2)
                                                .map(line -> line.split(" ")[0])
                                                .toList()
                                        : "");
                // Every end is tried with the next run, the others once for each state it can
                // leave.
                if (!then.equals("next run") && ended.equals(state)) {
                    forge.nextRun();
                    continue;
                }
                state = ended;
                states++;
                forge.nextRun();
                switch (then) {
                    case "take off" -> cleared(host.off(null), ended);
                    case "remove" -> {
                        host.repositories.clear();
                        if (forge.membersReach()) {
                            host.repositories.put("alpha/code", forge.repository);
                        }
                        cleared(
                                host.runInput(
                                        "remove", ProjectFixture.CENTRAL_TOKEN + "\n", "alpha"),
                                ended);
                        registeredAgain();
                    }
                    default -> {
                        if (beta != null) {
                            betaLands(beta);
                            beta.lose();
                        }
                        final Answer next = migrateWith(withToken);
                        assertThat(next.code()).as("after %s: %s", ended, next.err()).isZero();
                        landed(next);
                        assertThat(left(forge)).as("after %s", ended).isEqualTo(whole);
                        assertThat(entry()).as("after %s", ended).isEqualTo(entry);
                    }
                }
            }
        }
        assertThat(states).as("states an end left").isGreaterThan(10);
    }

    // Harm: a clearing that ends halfway leaves a half filled repository that passes for a landed
    // one.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aClearingEndedAtAnyCallIsEndedByTheNextRun(boolean named) throws Exception {
        left(named);
        landed(land());
        final int calls = forge.exchanges;
        int halfway = 0;
        for (int call = 1; call <= calls; call++) {
            for (boolean happens : List.of(false, true)) {
                forge.lose();
                forge.nextRun();
                left(named);
                forge.endsAt = call;
                forge.endHappens = happens;
                assertThatThrownBy(this::land)
                        .as("call %s of %s", call, calls)
                        .isInstanceOf(LandingForge.Ended.class);
                if (forge.owner.equals("alpha") && !forge.stands.equals("code")) {
                    halfway++;
                    assertThat(forge.repository)
                            .as("a member's push would be deleted with it")
                            .containsEntry("archived", true);
                }
                final String ended = forge.acts.toString();
                forge.nextRun();
                final Answer next = land();
                assertThat(next.code()).as("after %s: %s", ended, next.err()).isZero();
                landed(next);
            }
        }
        assertThat(halfway).as("ends between the moving and the deletion").isPositive();
    }

    /** What a landing left that died in its push, or between the naming and the hand-over. */
    private void left(boolean named) throws IOException {
        forge.unfinished("refs/heads/main");
        if (named) {
            forge.stand(LandingForge.ADMIN, "code");
        }
    }

    // Harm: a person's repository goes because its name looks like one a landing gives.
    @Test
    void aRepositoryNamedLikeALandingsOwnStaysWithoutARecordOfIt() throws Exception {
        final LandingForge page = new LandingForge(host, "landing-page", 3012);
        final LandingForge random = new LandingForge(host, "landing-0123456789abcdef", 3012);
        LandingForge.share(host, forge, page, random);
        for (LandingForge own : List.of(page, random)) {
            own.make();
            HostProjectCentralCheckTest.commit(own.local, "refs/heads/main", null);
        }
        final List<String> before =
                List.of(LandingForge.refs(page.local), LandingForge.refs(random.local));
        left(false);
        forge.refused = "push";
        assertThat(land().code()).as("a landing that clears up twice").isEqualTo(69);
        forge.refused = "";
        landed(land());
        for (LandingForge own : List.of(page, random)) {
            assertThat(own.repository).isNotNull();
            assertThat(own.acts).as("nothing was done to it").isEmpty();
        }
        assertThat(List.of(LandingForge.refs(page.local), LandingForge.refs(random.local)))
                .isEqualTo(before);
    }

    private Answer migrateWith(boolean token) {
        return migrate(ProjectFixture.ADDRESS, token ? ProjectFixture.CENTRAL_TOKEN : null);
    }

    private String entry() throws Exception {
        return Files.readString(host.manifest()).replaceAll("\"key_id\": ?[1-9][0-9]*", "");
    }

    private void cleared(Answer answer, String ended) throws Exception {
        assertThat(answer.code()).as("after %s: %s", ended, answer.err()).isZero();
        assertThat(forge.repository).as("on the forge after %s", ended).isNull();
        assertThat(unfinished()).as("the record after %s", ended).isFalse();
    }

    /** Makes one folder hold what the other holds and nothing else. */
    private static void copy(Path from, Path to) throws IOException {
        try (var files = Files.list(to)) {
            for (Path file : files.toList()) {
                if (!Files.exists(from.resolve(file.getFileName()))) {
                    Files.delete(file);
                }
            }
        }
        try (var files = Files.list(from)) {
            for (Path file : files.toList()) {
                Files.copy(
                        file,
                        to.resolve(file.getFileName()),
                        java.nio.file.StandardCopyOption.COPY_ATTRIBUTES,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Registers the project again, which the fixture's own forge answers. */
    private void registeredAgain() throws Exception {
        final var asked = host.forge;
        final var run = host.program;
        host.forge = call -> null;
        host.program = argv -> null;
        host.add();
        host.readKeys();
        host.repositories.clear();
        host.forge = asked;
        host.program = run;
    }

    // Harm: a repository the landing's record names is deleted where members can push to it.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRecordedRepositoryOutsideTheAdministratorsAccountIsKept(boolean takeOff)
            throws Exception {
        forge.unfinished("refs/heads/main");
        forge.stand("gamma", "code");
        final Answer answer = takeOff ? host.off(null) : land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("stands as gamma/code; keeping it");
        assertThat(forge.acts).doesNotContain("delete");
        assertThat(forge.repository).isNotNull();
        assertThat(unfinished()).isTrue();
    }

    // Harm: the ended run's transfer still goes through, and the next run deletes what it moved.
    @Test
    void aTransferThatEndsRightBeforeTheClearingKeepsTheRepository() throws Exception {
        forge.unfinished("refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*");
        final var asked = host.forge;
        host.forge =
                call -> {
                    if (call.path().endsWith("/transfer")) {
                        forge.armed = List.of();
                        forge.stand("alpha", "code");
                    }
                    return asked.apply(call);
                };
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(65);
        assertThat(forge.repository).isNotNull();
        assertThat(unfinished()).isTrue();
        host.forge = asked;
        final Answer next = land();
        assertThat(next.code()).as(next.err()).isZero();
        assertThat(forge.acts).doesNotContain("delete").endsWith("rule false");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 99})
    void aRecordWithoutARepositoryStartsTheLandingAnew(long id) throws Exception {
        forge.recorded(FILLING, id, forge.wanted());
        final Path ledger = ledger();
        landed(land());
        assertThat(forge.acts).containsExactlyElementsOf(WHOLE);
        assertThat(ledger)
                .as("the ledger of the repository that is gone would hide the new one's history")
                .doesNotExist();
    }

    // Harm: a repository the forge finished late stands for ever, since no record names it.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aMakingWithoutAKnownOutcomeKeepsItsRecord(boolean finishedLate) throws Exception {
        forge.refused = "make";
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(unfinished()).isTrue();
        final String filling = filling();
        if (finishedLate) {
            forge.make("porelo-admin", filling);
        }
        forge.refused = "";
        forge.acts.clear();
        forge.onAct =
                act -> {
                    if (act.equals("make")) {
                        assertThat(filling()).as("a late making still meets it").isEqualTo(filling);
                    }
                };
        landed(land());
        assertThat(forge.acts.contains("delete")).isEqualTo(finishedLate);
    }

    private String filling() {
        try {
            return Files.readAllLines(forge.record()).getFirst().substring("name ".length());
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    // Harm: work under the landing's own name is deleted although no answer said whose it is.
    @Test
    void aRepositoryWithRefsIsKeptWhileItsIdIsUnknown() throws Exception {
        forge.make("porelo-admin", FILLING);
        foreign();
        forge.recorded(FILLING, 0, forge.wanted());
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("porelo-admin/" + FILLING + " holds refs");
        assertThat(forge.acts).containsExactly("fetch");
        assertThat(unfinished()).isTrue();
    }

    // Harm: a full disk ends a landing with words that name no repository.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aLandingWhoseEndCannotBeWrittenNamesItsRepository(boolean resumed) throws Exception {
        if (resumed) {
            forge.handedOver("refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*");
        }
        forge.onAct =
                act -> {
                    if (act.equals("rule false") && forge.membersReach()) {
                        try {
                            Files.delete(forge.record());
                            Files.createDirectories(forge.record().resolve("kept"));
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("alpha/code stays unfinished");
        assertThat(forge.repository).as("a whole repository is kept").isNotNull();
    }

    private Path ledger() throws Exception {
        final String ledger = "/var/lib/porelo-host/arrivals/alpha/code.jsonl";
        host.directories("/var/lib/porelo-host/arrivals/alpha");
        host.write(ledger, "{\"verdict\":\"armed\"}\n");
        return host.files.at(ledger);
    }

    // Harm: an incomplete repository is pushed into again, or passes as central's copy.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anIncompleteRepositoryIsMadeAnew(boolean withMain) throws Exception {
        forge.unfinished(withMain ? new String[] {"refs/heads/main"} : new String[0]);
        final Path ledger = ledger();
        landed(land());
        assertThat(forge.acts).startsWith("fetch", "archive", "transfer", "delete", "make");
        assertThat(Files.exists(ledger))
                .as("the deleted repository's ledger would hide the new one's history")
                .isFalse();
    }

    @Test
    void anIncompleteRepositoryStaysWhileCentralGivesNothing() throws Exception {
        forge.unfinished();
        forge.centralAnswer = new HostPrograms.Result(128, "", "ssh: no route\n");
        assertThat(land().code()).isEqualTo(69);
        assertThat(forge.acts).containsExactly("fetch");
        assertThat(unfinished()).isTrue();
    }

    // Harm: a landing that died after its arming counts a push since then as settled, or never
    // ends.
    @Test
    void anArmedLandingIsSettledBesideTheWorkThatCameSince() throws Exception {
        forge.handedOver("refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*");
        foreign();
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(forge.acts)
                .as("no second arming, which would list the work")
                .containsExactly("rule false");
        assertThat(LandingForge.refs(forge.local)).contains("refs/heads/foreign");
        assertThat(unfinished()).isFalse();
    }

    // Harm: a member's deletion of a branch has the next run delete the armed repository.
    @Test
    void anArmedLandingIsFinishedWhateverAMemberDeletedSince() throws Exception {
        forge.handedOver("refs/heads/*:refs/heads/*");
        foreign();
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(forge.acts).containsExactly("rule false");
        assertThat(LandingForge.refs(forge.local))
                .contains("refs/heads/foreign")
                .doesNotContain("refs/tags/v1");
        assertThat(unfinished()).isFalse();
    }

    // Harm: nobody can approve or merge because the run died before the rule named the teams.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRepositoryHandedOverIsOnlyFinished(boolean withToken) throws Exception {
        forge.handedOver("refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*");
        landed(withToken ? migrateWithToken() : land());
        assertThat(forge.acts).containsExactly("rule false");
    }

    // Harm: the project has the repository and nothing tells that its landing did not end.
    @Test
    void aHandedOverRepositoryWhoseRuleFailsIsNamedAndFinishedByTheNext() throws Exception {
        forge.onAct =
                act -> {
                    if (act.equals("transfer")) {
                        forge.refused = "rule false";
                    }
                };
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("alpha/code stays unfinished");
        assertThat(forge.acts).doesNotContain("delete");
        assertThat(unfinished()).isTrue();
        forge.refused = "";
        forge.onAct = act -> {};
        landed(land());
    }

    @Test
    void aRepositoryWithoutARecordIsArrangedAsATokenMigrationDoes() throws Exception {
        forge.make();
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(forge.acts).containsExactly("settings", "rule false");
    }

    // Harm: the follow's time runs out and a half-made repository and a live token stay.
    @Test
    void anEndedDeadlineStillRemovesTheRepositoryAndTheTokens() throws Exception {
        final Instant end = Instant.EPOCH.plusSeconds(3600);
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        host.runtime = host.runtime.until(telling(now), end);
        forge.onAct =
                act -> {
                    if (act.equals("pushed")) {
                        now.set(end);
                    }
                };
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(forge.acts).endsWith("pushed", "archive", "transfer", "delete");
        assertThat(forge.repository).isNull();
        assertThat(unfinished()).isFalse();
    }

    private static Clock telling(AtomicReference<Instant> now) {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
    }

    // Harm: the token goes to whoever listens on a port the forge no longer has.
    @Test
    void aForgeThatCannotBeHeldIsSentNoToken() throws Exception {
        Files.delete(host.files.at("/run/porelo-features/forge.lock"));
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(forge.acts).doesNotContain("push").endsWith("delete");
    }

    // Harm: a later repository of that name passes as unfinished, or the project cannot go.
    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true", "true, true"})
    void takingOffAndRemovingEndAnUnfinishedLanding(boolean whole, boolean leaving)
            throws Exception {
        forge.unfinished("refs/heads/main");
        if (leaving) {
            // A run that cleared it up ended before the deletion.
            forge.stand("alpha", forge.stands);
            host.repositories.put("alpha/" + forge.stands, forge.repository);
            assertThat(host.run("central-state", "alpha").out())
                    .as("a member is told of it")
                    .contains("\"code\"")
                    .doesNotContain("landing-");
        }
        assertThat(new ProjectReadKeys(host.files, host.runtime).paths("alpha"))
                .as("a known file there")
                .contains(forge.record());
        forge.onAct =
                act -> assertThat(Files.exists(forge.record())).as("the record goes last").isTrue();
        final Answer answer =
                whole
                        ? host.runInput("remove", ProjectFixture.CENTRAL_TOKEN + "\n", "alpha")
                        : host.off(null);
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(forge.acts)
                .isEqualTo(leaving ? List.of("delete") : List.of("archive", "transfer", "delete"));
        assertThat(forge.repository).as("nothing stays").isNull();
        assertThat(unfinished()).isFalse();
    }

    // Harm: a landing's record excuses another repository under its name, which is then deleted.
    @ParameterizedTest
    @CsvSource({
        "empty, false",
        "empty, true",
        "central's commit, false",
        "central's commit, true",
        "its own commit, false",
        "its own commit, true"
    })
    void takingOffAndRemovingKeepAnotherRepositoryUnderTheName(String holds, boolean whole)
            throws Exception {
        final LandingForge other = another("alpha", "elsewhere");
        forge.unfinished("refs/heads/main");
        markTakenOff();
        other.make();
        switch (holds) {
            case "empty" -> {}
            case "its own commit" ->
                    HostProjectCentralCheckTest.commit(other.local, "refs/heads/main", null);
            default ->
                    ProjectTestGit.git(
                            forge.central, "push", "-q", other.local.toString(), "refs/heads/main");
        }
        host.repositories.put("alpha/code", other.repository);
        final Answer answer =
                whole
                        ? host.runInput("remove", ProjectFixture.CENTRAL_TOKEN + "\n", "alpha")
                        : host.off(null);
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("alpha/code has no confirmed read key");
        assertThat(other.repository).as("somebody's repository").isNotNull();
        assertThat(other.acts).isEmpty();
        assertThat(forge.repository).as("the landing's own").isNotNull();
        assertThat(forge.acts).isEmpty();
        assertThat(unfinished()).as("its record still tells where it stands").isTrue();
    }

    // Harm: a repository taken off this host never comes back, or its follow refuses it for good.
    @Test
    void aRepositoryTakenOffLandsAgainAndLosesItsMark() throws Exception {
        markTakenOff();
        landed(land());
        assertThat(takenOff()).isFalse();
    }

    // Harm: a repository somebody made in place of the one taken off passes as central's.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRepositoryBesideAnEntryTakenOffIsRefusedUnchanged(boolean withToken) throws Exception {
        forge.make();
        markTakenOff();
        final String manifest = Files.readString(host.manifest());
        final Answer answer = withToken ? migrateWithToken() : land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("no migration from the project's central address");
        assertThat(forge.acts).isEmpty();
        assertThat(Files.readString(host.manifest())).isEqualTo(manifest);
    }

    // Harm: the entry says that a repository is here which the failed run deleted.
    @Test
    void aFailedLandingLeavesTheMark() throws Exception {
        markTakenOff();
        forge.refused = "actions true";
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(forge.repository).isNull();
        assertThat(takenOff()).isTrue();
    }

    // Harm: central's workflows run on this host for every branch and tag that was landed.
    @Test
    void aForgeThatDoesNotFinishWithThePushKeepsActionsOff() throws Exception {
        forge.refused = "flush";
        final Answer answer = land();
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("could not finish with its pushes");
        assertThat(forge.acts).doesNotContain("actions true");
        assertThat(forge.runs).isZero();
        assertThat(forge.repository).isNull();
    }

    // Harm: a landing that died can be ended by no migration with a token.
    @Test
    void aTokenMigrationEndsTheUnfinishedLandingOfAnEntryTakenOff() throws Exception {
        forge.handedOver("refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*");
        markTakenOff();
        landed(migrateWithToken());
        assertThat(forge.acts).containsExactly("rule false");
        assertThat(takenOff()).isFalse();
    }

    // Harm: after a landing, a repository made otherwise in place of the deleted one is trusted.
    @Test
    void takingOffALandedRepositoryMarksItsEntryAgain() throws Exception {
        markTakenOff();
        landed(land());
        final Answer answer = host.off(null);
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(forge.repository).isNull();
        assertThat(takenOff()).isTrue();
    }

    // Harm: a repository whose new landing broke off can never leave the host.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnfinishedLandingOfAnEntryTakenOffCanBeTakenOff(boolean handedOver) throws Exception {
        if (handedOver) {
            forge.handedOver("refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*");
        } else {
            forge.unfinished("refs/heads/main");
        }
        markTakenOff();
        final Answer answer = host.off(null);
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(forge.repository).isNull();
        assertThat(unfinished()).isFalse();
        assertThat(takenOff()).isTrue();
    }

    // Harm: the token sent over the git port could administer the forge.
    @Test
    void thePushsTokenMayOnlyWriteRepositories() {
        assertThat(land().code()).isZero();
        assertThat(forge.tokensMade)
                .filteredOn(made -> made.startsWith("porelo-host-landing-push-"))
                .singleElement()
                .asString()
                .endsWith(" write:repository");
    }
}
