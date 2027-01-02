package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.HostJson.*;

import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class HostFollowProjectsTest {
    @TempDir Path directory;
    FollowFixture f;

    // A new timer pass must not make a killed refresh's member publication live again.
    @Test
    void theNextFollowKeepsMemberAccessWhileFetching() throws Exception {
        f.migrated();
        f.run();
        item(
                fields(
                        "state",
                        "taking",
                        "taking_since",
                        "2026-11-03T00:00:00Z",
                        "taking_done",
                        0,
                        "taking_total",
                        1));
        final var central = f.json(FollowFixture.ORG + "central/alpha.json");
        central.putAll(
                fields(
                        "state",
                        "taking",
                        "taking_since",
                        "2026-11-03T00:00:00Z",
                        "taking_done",
                        0,
                        "taking_total",
                        1));
        f.write(FollowFixture.ORG + "central/alpha.json", HostJson.write(central));
        final var fetched = new java.util.concurrent.atomic.AtomicBoolean();
        f.before =
                argv -> {
                    if (!argv.contains("fetch")) return;
                    fetched.set(true);
                    try {
                        assertThat(
                                        (int)
                                                        Files.getAttribute(
                                                                f.path(
                                                                        FollowFixture.ORG
                                                                                + "central"),
                                                                "unix:mode")
                                                & 0777)
                                .as("the fetch leaves member access to the last publication open")
                                .isEqualTo(0711);
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                };
        f.run();
        assertThat(fetched).isTrue();
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .doesNotContainKeys("taking_since", "taking_done", "taking_total");
    }

    // A terminated refresh must be retryable with a fresh token.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void refreshClearsStaleTakingProgressAndRefusesAnUnneededToken(boolean installedForge)
            throws Exception {
        f.migrated();
        final var item = new LinkedHashMap<>(f.item());
        item.put("state", "taking");
        item.put("taking_since", "2026-11-03T00:00:00Z");
        item.put("taking_done", 0);
        item.put("taking_total", 1);
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(Map.of("alpha", item)));
        if (!installedForge) f.write("/etc/porelo-host/forge.conf", "host=build-host\naccount=\n");
        // Its repositories all taken, a dead run's taking leaves nothing for a token to do.
        assertThatThrownBy(() -> f.refresh(ProjectFixture.CENTRAL_TOKEN))
                .hasMessageContaining("nothing on this host waits for a token");
        assertThat(f.item())
                .as("the next run removes abandoned progress")
                .containsEntry("state", "carried")
                .doesNotContainKeys("taking_since", "taking_done", "taking_total");
    }

    // A person must see the token being used and each completed copy during a slow refresh.
    @Test
    void aTokenRunPublishesEachCompletedRepositoryForCurrentMembers() throws Exception {
        f.migrated();
        final var repositories = new LinkedHashMap<String, Object>();
        for (String name : List.of("one", "two", "three")) {
            repositories.put(
                    name,
                    fields(
                            "review",
                            "required",
                            "central",
                            "https://forge.example.org/acme/" + name + ".git"));
        }
        repositories.put("alias", repositories.get("one"));
        repositories.put("local", fields("review", "required", "central", null));
        f.verified.put("repositories", repositories);
        f.run();
        final var measured = f.json(FollowFixture.ORG + "central/alpha.json");
        assertThat(measured.get("repositories"))
                .asList()
                .as("the preserved measurement covers the existing code repository")
                .singleElement()
                .satisfies(value -> assertThat(row(value)).containsEntry("repository", "code"));
        ((List<?>) f.project().get("members"))
                .removeIf(value -> "charlie".equals(row(value).get("login")));
        f.next("b");
        final List<Map<String, Object>> snapshots = new ArrayList<>();
        final List<Map<String, Object>> publications = new ArrayList<>();
        final List<List<String>> readers = new ArrayList<>();
        final List<Integer> modes = new ArrayList<>();
        final List<String> publishedAcls = new ArrayList<>();
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")
                            && argv.getLast()
                                    .startsWith(f.path(FollowFixture.ORG + "central").toString()))
                        publishedAcls.add(argv.get(2));
                };
        final Instant takingSince = f.now;
        f.project.beforeCall =
                call -> {
                    if (!call.method().equals("POST")
                            || !call.path().equals("/api/v1/admin/users/porelo-admin/repos"))
                        return;
                    snapshots.add(f.item());
                    f.now = f.now.plusSeconds(1);
                    publications.add(f.json(FollowFixture.ORG + "central/alpha.json"));
                    try {
                        readers.add(f.readers(FollowFixture.ORG + "central/alpha.json"));
                        modes.add(
                                (int)
                                                Files.getAttribute(
                                                        f.path(FollowFixture.ORG + "central"),
                                                        "unix:mode")
                                        & 0777);
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                };
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(snapshots)
                .as("three deduplicated copies, final progress %s", f.item())
                .hasSize(3);
        assertThat(snapshots)
                .extracting(
                        row ->
                                row.get("taking_done") instanceof Number number
                                        ? number.intValue()
                                        : -1)
                .containsExactly(0, 1, 2);
        assertThat(snapshots)
                .allSatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("state", "taking")
                                        .containsEntry("taking_since", takingSince.toString()));
        assertThat(snapshots)
                .extracting(row -> ((Number) row.get("taking_total")).intValue())
                .containsOnly(3);
        assertThat(publications)
                .extracting(
                        row ->
                                row.get("taking_done") instanceof Number number
                                        ? number.intValue()
                                        : -1)
                .containsExactly(0, 1, 2);
        final var identity = f.processes.current();
        assertThat(publications)
                .allSatisfy(
                        row -> {
                            assertThat(row).containsEntry("state", "taking");
                            assertThat(((Number) row.get("taking_pid")).longValue())
                                    .as("publication names this follow process")
                                    .isEqualTo(ProcessHandle.current().pid());
                            assertThat(((Number) row.get("taking_pid_start")).longValue())
                                    .isEqualTo(identity.start());
                            assertThat(row).containsEntry("taking_boot", identity.boot());
                            assertThat(row.get("taking_boot"))
                                    .asString()
                                    .matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
                            assertThat(row)
                                    .as(
                                            "progress preserves the last measured distances and their time")
                                    .containsEntry("read_at", measured.get("read_at"))
                                    .containsEntry("repositories", measured.get("repositories"));
                        });
        assertThat(snapshots)
                .allSatisfy(
                        row ->
                                assertThat(row)
                                        .as(
                                                "root progress does not carry the member liveness identity")
                                        .doesNotContainKeys(
                                                "taking_pid", "taking_pid_start", "taking_boot"));
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .as("a completed publication has no process identity")
                .doesNotContainKeys("taking_pid", "taking_pid_start", "taking_boot");
        assertThat(publishedAcls)
                .as("every publication in this run excludes the departed member")
                .isNotEmpty()
                .allSatisfy(
                        acl ->
                                assertThat(acl)
                                        .doesNotContain(
                                                "user:" + f.accounts.get("charlie") + ":r--"));
        assertThat(readers)
                .allSatisfy(
                        acl ->
                                assertThat(acl)
                                        .as(
                                                "the removed member has no ACL entry on any mid-run publication")
                                        .doesNotContain(
                                                "user:" + f.accounts.get("charlie") + ":r--")
                                        .contains("user:" + f.accounts.get("bob") + ":r--"));
        assertThat(modes)
                .as("current members can traverse the directory mid-run")
                .containsOnly(0711);
        assertThat(f.item())
                .containsEntry("state", "carried")
                .doesNotContainKeys("taking_since", "taking_total", "taking_done");
    }

    // A failed copy still needs a token and must not look fully carried.
    @Test
    void aFailedNamedCopyStillWaitsWithItsReason() throws Exception {
        f.migrated();
        f.verified.put(
                "repositories",
                fields(
                        "extra",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/extra.git")));
        f.project.replies.put(
                "POST /admin/users/porelo-admin/repos", new ProjectFixture.Reply(503, null));
        f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .doesNotContainKeys("taking_since", "taking_total", "taking_done");
        assertThat(f.item().get("why")).asString().contains("extra", "503");
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .containsEntry("state", "waiting-for-token")
                .doesNotContainKeys(
                        "taking_since",
                        "taking_done",
                        "taking_total",
                        "taking_pid",
                        "taking_pid_start",
                        "taking_boot");
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json").get("why"))
                .asString()
                .contains("extra", "503");
    }

    // An unexpected failure must not leave progress that claims a project is still being copied.
    @Test
    void anExceptionDuringCopyClearsTakingFields() throws Exception {
        f.migrated();
        f.verified.put(
                "repositories",
                fields(
                        "extra",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/extra.git"),
                        "second",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/second.git")));
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")
                            && "taking".equals(f.item().get("state"))
                            && f.item().get("taking_done") instanceof Number done
                            && done.intValue() == 1)
                        throw new IllegalStateException("copy interrupted");
                };
        assertThatThrownBy(() -> f.passThenRefresh(ProjectFixture.CENTRAL_TOKEN))
                .isInstanceOf(RuntimeException.class);
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .doesNotContainKeys("taking_since", "taking_total", "taking_done");
        assertThat(f.item().get("why")).asString().contains("second", "ended before");
    }

    // A migrated project without an address cannot finish a repository pass that never starts.
    @Test
    void aMigratedProjectWithoutAnAddressNeverLeavesTaking() throws Exception {
        f.migrated();
        f.verified.put(
                "repositories",
                fields(
                        "extra",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/extra.git")));
        f.run();
        f.project().put("address", null);
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertNoTaking("alpha");
    }

    // An abort on the first project must clean up every project the reconcile pass started.
    @Test
    void aRepositoryAbortClearsEveryTakingProject() throws Exception {
        f.migrated();
        f.verified.put(
                "repositories",
                fields(
                        "extra",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/extra.git")));
        f.run();
        final var applied = f.applied();
        final var beta = FollowFixture.project("beta");
        applied.put("projects", List.of(f.project(), beta));
        f.write(FollowFixture.ORG + "applied.json", HostJson.write(applied));
        final var alpha = f.item();
        alpha.putAll(fields("state", "taking", "taking_since", f.now.toString()));
        final var second = new LinkedHashMap<>(alpha);
        f.write(
                FollowFixture.ORG + "host-projects.json",
                HostJson.write(Map.of("alpha", alpha, "beta", second)));
        final var failed = new java.util.concurrent.atomic.AtomicBoolean();
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")
                            && "taking".equals(f.item().get("state"))
                            && f.item().get("taking_done") instanceof Number done
                            && done.intValue() == 0
                            && failed.compareAndSet(false, true))
                        throw new IOException("repository publication interrupted");
                };
        final Path lock = f.path(HostFollowLock.PATH);
        try (var held = HostFollowLock.acquire(lock)) {
            final var projects =
                    new FollowProjects(
                            f.context(),
                            (origin, token) -> f.project.central(token),
                            () -> HostJson.object(f.progress()));
            assertThatThrownBy(
                            () ->
                                    projects.repositories(
                                            HostJson.object(applied),
                                            ProjectFixture.CENTRAL_TOKEN.getBytes(
                                                    java.nio.charset.StandardCharsets.US_ASCII)))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("interrupted");
            HostStatusView.write(f.context(), 2001);
            assertNoTaking("alpha", "beta");
        }
        assertThat(failed).isTrue();
    }

    private void assertNoTaking(String... names) {
        final var raw = f.progress();
        for (String name : names) {
            assertThat(row(raw.get(name)))
                    .as("raw progress for %s", name)
                    .doesNotContainEntry("state", "taking")
                    .doesNotContainKeys("taking_since", "taking_done", "taking_total");
            final Path file = f.path(FollowFixture.ORG + "central/" + name + ".json");
            if (Files.exists(file))
                assertThat(f.json(FollowFixture.ORG + "central/" + name + ".json"))
                        .as("member progress for %s", name)
                        .doesNotContainEntry("state", "taking")
                        .doesNotContainKeys(
                                "taking_since",
                                "taking_done",
                                "taking_total",
                                "taking_pid",
                                "taking_pid_start",
                                "taking_boot");
        }
        if (Files.exists(f.path(HostStatusView.PATH)))
            assertThat(HostJson.array(f.json(HostStatusView.PATH).get("projects")))
                    .allSatisfy(
                            value ->
                                    assertThat(row(value))
                                            .doesNotContainEntry("state", "taking")
                                            .doesNotContainKeys(
                                                    "taking_since", "taking_done", "taking_total"));
    }

    // One run has one identity even when it publishes progress repeatedly.
    @Test
    void oneFollowCapturesItsProcessIdentityOnlyOnce() throws Exception {
        f.migrated();
        f.verified.put(
                "repositories",
                fields(
                        "one",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/one.git"),
                        "two",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/two.git")));
        f.run();
        f.processReads = 0;
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.processReads)
                .as("every publication reuses the run's captured identity")
                .isEqualTo(1);
    }

    // Before the signed repository file is read, counts must not imply invented work.
    @Test
    void theFirstMigrationPublishesTakingWhileStillCounting() throws Exception {
        f.forge();
        f.run();
        final var snapshots = new ArrayList<Map<String, Object>>();
        final var publications = new ArrayList<Map<String, Object>>();
        f.project.beforeCall =
                call -> {
                    if (call.path().equals("/api/v1/admin/users/porelo-admin/repos")) {
                        snapshots.add(f.item());
                        publications.add(f.json(FollowFixture.ORG + "central/alpha.json"));
                    }
                };
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(snapshots)
                .as("the primary repository is migrated once")
                .hasSize(1)
                .allSatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("state", "taking")
                                        .containsKey("taking_since")
                                        .doesNotContainKeys("taking_done", "taking_total"));
        assertThat(publications)
                .hasSize(1)
                .allSatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("state", "taking")
                                        .containsKeys(
                                                "taking_since",
                                                "taking_pid",
                                                "taking_pid_start",
                                                "taking_boot")
                                        .doesNotContainKeys("taking_done", "taking_total"));
        assertNoTaking("alpha");
    }

    // Supplying a token when all copies are present must not announce nonexistent work.
    @Test
    void aTokenWithNothingToTakeIsRefusedAndNeverPublishesTaking() throws Exception {
        f.migrated();
        f.run();
        final var states = new ArrayList<Object>();
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")) states.add(f.item().get("state"));
                };
        f.processReads = 0;
        assertThatThrownBy(() -> f.refresh(ProjectFixture.CENTRAL_TOKEN))
                .hasMessageContaining("nothing on this host waits for a token");
        assertThat(states).as("what a refused token published").isEmpty();
        assertThat(f.processReads).as("no taking identity is captured for an idle token").isZero();
        assertNoTaking("alpha");
    }

    // Alias names must not retry the same failed migration or lose either repository reason.
    @Test
    void aFailingCentralUrlSharedByTwoNamesIsAttemptedOnlyOnce() throws Exception {
        f.migrated();
        final var repository =
                fields("review", "required", "central", "https://forge.example.org/acme/extra.git");
        f.verified.put("repositories", fields("one", repository, "two", repository));
        f.run();
        f.project.replies.put(
                "POST /admin/users/porelo-admin/repos", new ProjectFixture.Reply(503, null));
        final var attempts = new java.util.concurrent.atomic.AtomicInteger();
        f.project.beforeCall =
                call -> {
                    if (call.path().equals("/api/v1/admin/users/porelo-admin/repos"))
                        attempts.incrementAndGet();
                };
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(attempts.get())
                .as("one shared failing address has one migration attempt")
                .isEqualTo(1);
        assertThat(f.item().get("why")).asString().contains("one", "two", "503");
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .containsEntry("state", "waiting-for-token");
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json").get("why"))
                .asString()
                .contains("one", "two", "503");
        assertNoTaking("alpha");
    }

    // A publication IOException during reconcile must not leave any live-looking owner state.
    @Test
    void aReconcilePublicationIOExceptionClearsTaking() throws Exception {
        f.migrated();
        f.run();
        final var item = f.item();
        item.put("migrated", false);
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(Map.of("alpha", item)));
        final var failed = new java.util.concurrent.atomic.AtomicBoolean();
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")
                            && "taking".equals(f.item().get("state"))
                            && failed.compareAndSet(false, true))
                        throw new IOException("migration publication interrupted");
                };
        try (var held = HostFollowLock.acquire(f.path(HostFollowLock.PATH))) {
            final var projects =
                    new FollowProjects(
                            f.context(),
                            (origin, token) -> f.project.central(token),
                            () -> HostJson.object(f.progress()));
            final byte[] token =
                    ProjectFixture.CENTRAL_TOKEN.getBytes(
                            java.nio.charset.StandardCharsets.US_ASCII);
            projects.reconcile(HostJson.object(f.applied()), null, token);
            assertThatThrownBy(() -> projects.land(HostJson.object(f.applied()), token))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("interrupted");
            HostStatusView.write(f.context(), 2001);
            assertNoTaking("alpha");
        }
        assertThat(failed).isTrue();
    }

    // The helper converts central IOExceptions to a refusal without retaining taking progress.
    @Test
    void aMigrateIOExceptionLeavesNoTakingPublication() throws Exception {
        f.forge();
        f.run();
        final var attempted = new java.util.concurrent.atomic.AtomicBoolean();
        final var follow =
                new HostFollow(
                        f.host,
                        f.project.files,
                        f.runtime,
                        f.clock,
                        new PrintWriter(f.journal, true),
                        (origin, token) ->
                                new CentralForge(
                                        () -> {
                                            attempted.set(true);
                                            throw new org.fuin.porelo.build.api.ForgeAdminRefused(
                                                    org.fuin.porelo.build.api.ForgeAdminRefused
                                                            .Reason.UNREACHABLE);
                                        }),
                        f.processes);
        follow.run(
                "refresh",
                Map.of(),
                new ByteArrayInputStream(
                        ProjectFixture.CENTRAL_TOKEN.getBytes(
                                java.nio.charset.StandardCharsets.US_ASCII)));
        assertThat(attempted).as("migrate reached the failing central transport").isTrue();
        assertNoTaking("alpha");
    }

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
    }

    private Map<String, Object> publication() {
        return f.json(FollowFixture.ORG + "projects/alpha.json");
    }

    private static Map<String, Object> row(Object value) {
        return (Map<String, Object>) value;
    }

    // A chosen name is kept as its card says it, trimmed, and never shown.
    @ParameterizedTest
    @ValueSource(
            strings = {"Bob", "Bob, B=One", "Bob \"B\" \\ {\"secrets\"=false}", " Bob, B=One "})
    void chosenNamesAreKeptTrimmedAndNeverShown(String display) throws Exception {
        f.person(1).put("name", display);
        f.person(2).put("name", "Charlie Chosen");
        f.run();
        assertThat(f.commands.toString() + f.journal).doesNotContain(display, "Charlie Chosen");
        assertThat(row(((List<?>) f.applied().get("persons")).get(1)))
                .containsEntry("name", display.strip());
    }

    // A malformed display must not block a different person's access removal or leak its value.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "Bad:Name",
                "Bad@Name",
                "Bad\u0001Name",
                "Bad\u200dName",
                "TOO_LONG",
                "NOT_TEXT",
                "VERY_LONG"
            })
    void invalidNamesDoNotPreventRevocation(String invalid) throws Exception {
        final Object display =
                invalid.equals("TOO_LONG")
                        ? "X".repeat(65)
                        : invalid.equals("NOT_TEXT")
                                ? Map.of("bad", "value")
                                : invalid.equals("VERY_LONG")
                                        ? "\u2000".repeat(180_000) + "Bad:Name"
                                        : invalid;
        f.person(1).put("name", display);
        f.person(2).put("revoked", true);
        f.run();
        assertThat(new HostRecords(f.host).read().get("charlie").locked()).isTrue();
        assertThat(row(((List<?>) f.applied().get("persons")).get(1)))
                .containsEntry("name", null)
                .containsEntry("name_refused", true);
        if (!invalid.isBlank()) {
            assertThat(f.journal.toString() + f.item().get("why"))
                    .doesNotContain(display.toString());
        }
    }

    private void item(Map<String, Object> change) throws Exception {
        final var entries = f.progress();
        final var item = row(entries.get("alpha"));
        item.putAll(change);
        f.write(FollowFixture.ORG + "host-projects.json", HostJson.write(entries));
    }

    // A project waiting before its first migration must not be presented as already carried.
    @Test
    void aNeverMigratedProjectPublishesItsWaitingState() throws Exception {
        f.forge();
        f.run();
        assertThat(f.path(FollowFixture.ORG + "central/alpha.json")).exists();
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .containsEntry("state", "waiting-for-token");
        assertThat(f.project.centralCalls).isEmpty();
    }

    // A person cannot complete first migration without knowing which credential the host needs.
    @Test
    void aFirstMigrationWaitExplainsTheTokenAction() throws Exception {
        f.forge();
        f.run();
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json").get("why"))
                .asString()
                .contains("forge token", "read key it carries");
    }

    // Harm: a key central refuses stops the follow, or the person never learns why nothing comes.
    @Test
    void aCarriedKeyCentralRefusesWaitsWithItsWordsUntilATokenTakesTheProject() throws Exception {
        f.imported();
        f.centralRefuses("code");
        final String manifest = f.read(FollowFixture.ORG + "read/projects/alpha/repositories.json");
        assertThatCode(f::run)
                .as("a pass that had no token and took nothing is no failed pass")
                .doesNotThrowAnyException();
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .doesNotContainKey("migrated");
        assertThat(f.item().get("migrate_refused"))
                .isEqualTo("the central forge refused the project's read key for code (exit 69)");
        assertThat(f.item().get("why"))
                .asString()
                .contains("read key it carries", (String) f.item().get("migrate_refused"));
        assertThat(f.project.centralCalls).as("calls that need a token").isEmpty();
        assertThat(f.read(FollowFixture.ORG + "read/projects/alpha/repositories.json"))
                .as("adding the project keeps the imported read keys")
                .isEqualTo(manifest);
        assertThat(f.path(FollowFixture.ORG + "read/projects/alpha/code")).exists();
        assertNoTaking("alpha");
        f.centralTakes("code");
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.item())
                .containsEntry("state", "carried")
                .containsEntry("migrated", true)
                .doesNotContainKey("migrate_refused");
    }

    // Harm: a key central never confirmed is used, and its refusal hides that a token is needed.
    @Test
    void aProjectWhoseKeyIsNotConfirmedWaitsWithoutATry() throws Exception {
        f.imported();
        f.centralEntry("code", ProjectFixture.ADDRESS, 0);
        f.run();
        assertThat(f.item())
                .containsEntry("state", "waiting-for-token")
                .doesNotContainKey("migrate_refused");
    }

    /** Runs a pass without a token and returns the progress of each publication of a taking. */
    private List<Map<String, Object>> takings() throws Exception {
        final List<Map<String, Object>> seen = new ArrayList<>();
        f.before =
                argv -> {
                    if (argv.getFirst().endsWith("/setfacl")
                            && Files.exists(f.path(FollowFixture.ORG + "host-projects.json"))
                            && "taking".equals(f.item().get("state"))) seen.add(f.item());
                };
        f.run();
        return seen;
    }

    private static Map<String, Object> central(String repository) {
        return fields(
                "review",
                "required",
                "central",
                "https://forge.example.org/acme/" + repository + ".git");
    }

    // Harm: progress counts repositories no pass without a token can take and never ends.
    @Test
    void aPassWithoutATokenTriesAndCountsOnlyTheCarriedRepositories() throws Exception {
        f.migrated();
        f.centralEntry("one", "https://forge.example.org/acme/one.git", 2);
        f.centralEntry("two", "https://forge.example.org/acme/two.git", 0);
        f.verified.put(
                "repositories",
                fields("one", central("one"), "two", central("two"), "three", central("three")));
        f.project.landings("one");
        f.centralRefuses("one");
        assertThat(takings())
                .isNotEmpty()
                .allSatisfy(
                        row ->
                                assertThat(((Number) row.get("taking_total")).intValue())
                                        .as("only the repository with a confirmed key")
                                        .isEqualTo(1));
        final var reasons = row(f.item().get("repositories_why"));
        assertThat(reasons)
                .containsEntry("two", "waits for a central token")
                .containsEntry("three", "waits for a central token");
        assertThat(reasons)
                .containsEntry(
                        "one",
                        "the central forge refused the project's read key for one (exit 69)");
        assertThat(f.item()).containsEntry("state", "waiting-for-token");
        assertNoTaking("alpha");
    }

    // Harm: a repository central spells with capitals is never found, or another one's key is used.
    @ParameterizedTest
    @ValueSource(strings = {"Engine", "engine"})
    void aCarriedKeyIsFoundByCentralsOwnSpelling(String entry) throws Exception {
        f.migrated();
        f.centralEntry(entry, "https://forge.example.org/acme/" + entry + ".git", 2);
        f.verified.put("repositories", fields("component", central("Engine")));
        f.project.landings("Engine");
        f.centralRefuses("Engine");
        assertThat(takings().isEmpty())
                .as("the entry %s is no key for acme/Engine", entry)
                .isEqualTo(entry.equals("engine"));
    }

    // Harm: the person brings a token that cannot help, since the host's own keys do not read.
    @Test
    void anUnreadableManifestIsTheReasonARepositoryWaits() throws Exception {
        f.migrated();
        f.verified.put("repositories", fields("one", central("one")));
        f.run();
        f.write(FollowFixture.ORG + "read/projects/alpha/repositories.json", "{}");
        assertThatThrownBy(f::run).hasMessageContaining("no valid central address");
        assertThat(row(f.item().get("repositories_why")).get("one"))
                .asString()
                .contains("manifest is malformed");
    }

    // Harm: a half-landed repository's commits count as settled, or a member pushes from it.
    @Test
    void anUnfinishedLandingIsNeitherArmedNorInThePushConfigurations() throws Exception {
        f.migrated();
        f.project.repositories.put(
                "alpha/extra", new LinkedHashMap<>(Map.of("name", "extra", "original_url", "")));
        f.centralEntry("Extra", "https://forge.example.org/acme/Extra.git", 2);
        f.run();
        assertThat(f.pushConfigurations().getLast()).contains("repository extra ");
        f.commands.clear();
        f.inputs.clear();
        final var context = f.context();
        new FollowProjects(
                        context,
                        (origin, token) -> f.project.central(token),
                        () -> HostJson.object(f.progress()),
                        new ProjectMeasurements(f.project.files, f.runtime, f.clock),
                        (project, repository) ->
                                project.equals("alpha") && repository.equals("Extra"))
                .members(HostJson.object(f.applied()), new FollowPeople(context));
        assertThat(f.commands)
                .filteredOn(argv -> argv.stream().anyMatch(a -> a.contains("custom_hooks_dir")))
                .as("the arming is told to pass the unfinished repository over")
                .singleElement()
                .satisfies(argv -> assertThat(argv).endsWith("alpha", "!extra"));
        assertThat(f.pushConfigurations())
                .isNotEmpty()
                .allSatisfy(
                        text ->
                                assertThat(text)
                                        .contains("repository code ")
                                        .doesNotContain("repository extra "));
    }

    /** The accounts whose push configuration of a project was taken, and every command's answer. */
    private List<String> removals(boolean fails) {
        final List<String> logins = new ArrayList<>();
        f.override =
                argv -> {
                    if (argv.stream()
                            .noneMatch(a -> a.startsWith("rm -f \"$HOME/.config/porelo-host/push")))
                        return null;
                    logins.add(argv.get(argv.indexOf("-u") + 1));
                    return new HostPrograms.Result(fails ? 1 : 0, "");
                };
        return logins;
    }

    private void withoutCharlie() {
        ((List<?>) f.project().get("members"))
                .removeIf(member -> "charlie".equals(row(member).get("login")));
        f.next("b");
    }

    // Harm: somebody taken out of a project keeps its push configuration for good.
    @Test
    void aMemberWhoLeftLosesThePushConfigurationWithTheNextFollow() throws Exception {
        f.migrated();
        f.run();
        withoutCharlie();
        final List<String> removed = removals(false);
        final var removal = f.override;
        f.override =
                argv ->
                        argv.stream().anyMatch(a -> a.contains("custom_hooks_dir"))
                                ? new HostPrograms.Result(1, "")
                                : removal.apply(argv);
        assertThatThrownBy(f::run).hasMessageContaining("could not arm");
        f.override = removal;
        f.run();
        assertThat(removed).as("taken by the end of the second follow").containsExactly("charlie");
        f.run();
        assertThat(removed).as("a later follow starts no removal again").hasSize(1);
    }

    // Harm: a removal that failed once is never tried again.
    @Test
    void aRemovalThatFailedIsTriedAgainByTheNextFollow() throws Exception {
        f.migrated();
        f.run();
        withoutCharlie();
        final List<String> failed = removals(true);
        assertThatThrownBy(f::run).hasMessageContaining("could not be removed");
        assertThat(failed).containsOnly("charlie");
        assertThat(f.project.teams.get(2L).get("members"))
                .as("the rights go although the file stayed")
                .asString()
                .doesNotContain("charlie");
        final List<String> removed = removals(false);
        f.run();
        f.run();
        assertThat(removed).containsExactly("charlie");
    }

    // Harm: a forge that is down keeps the push configuration of somebody who left.
    @Test
    void aForgeThatDoesNotAnswerKeepsNobodysPushConfiguration() throws Exception {
        f.migrated();
        f.run();
        withoutCharlie();
        final List<String> removed = removals(false);
        f.forgeBefore =
                call -> {
                    throw new HostRefusal(69, "the forge does not answer");
                };
        assertThatThrownBy(f::run).hasMessageContaining("the forge did not answer GET");
        assertThat(removed).containsExactly("charlie");
    }

    // Harm: a forge that is slow on every follow keeps a gone member's push configuration for good.
    @ParameterizedTest
    @ValueSource(strings = {"left the project", "left the organization", "revoked", "expired"})
    void aForgeThatUsesUpTheFollowKeepsNobodysPushConfiguration(String how) throws Exception {
        f.migrated();
        f.run();
        switch (how) {
            case "left the project" -> withoutCharlie();
            case "left the organization" -> {
                withoutCharlie();
                ((List<?>) f.answer.get("persons"))
                        .removeIf(person -> "charlie".equals(row(person).get("login")));
            }
            case "revoked" -> f.person(2).put("revoked", true);
            default -> f.person(2).put("expires", "2026-11-03");
        }
        f.next("b");
        final List<String> removed = removals(false);
        final List<String> asked = new ArrayList<>();
        f.forgeBefore =
                call -> {
                    asked.add(call.path());
                    f.now = f.now.plusSeconds(301);
                };
        assertThat(catchThrowable(f::run)).as("the follow ran out of time").isNotNull();
        assertThat(asked).as("the forge was asked").isNotEmpty();
        assertThat(removed).containsExactly("charlie");
        assertThat(f.item().get("push_configured")).isEqualTo(List.of("bob"));
    }

    // Harm: the members of a project that left the card keep its push configuration for good.
    @Test
    void aProjectThatLeftTheCardIsKeptUntilItsPushConfigurationsAreTaken() throws Exception {
        f.migrated();
        f.run();
        f.answer.put("projects", List.of());
        f.next("b");
        final List<String> failed = removals(true);
        assertThatThrownBy(f::run).hasMessageContaining("could not be removed");
        assertThat(failed).containsOnly("bob", "charlie");
        assertThat(f.project.organizations).as("the organization is gone").doesNotContain("alpha");
        final List<String> removed = removals(false);
        f.run();
        assertThat(removed).containsExactly("bob", "charlie");
        assertThat(f.progress()).doesNotContainKey("alpha");
    }

    // Harm: a host whose progress never named the holders misses the one an earlier follow missed.
    @Test
    void progressThatNamesNoHoldersHasEverybodyElsesPushConfigurationTakenOnce() throws Exception {
        f.migrated();
        withoutCharlie();
        final List<String> removed = removals(false);
        f.run();
        assertThat(removed)
                .as("everybody the host has recorded but the project's member")
                .containsExactly("alice", "charlie");
        f.run();
        assertThat(removed).hasSize(2);
    }

    // An interrupted follow must not reopen old carrying progress after a project starts waiting.
    @Test
    void replacingProgressKeepsOldCarryingStatusClosed() throws Exception {
        f.migrated();
        f.run();
        item(fields("state", "waiting-for-token", "why", "needs a forge token"));
        final var original = f.project.files;
        final Path central = f.path(FollowFixture.ORG + "central");
        new ProjectMeasurements(original, f.runtime, f.clock).revoke();
        f.project.files =
                new ProjectFiles(
                        original.root,
                        original.owner,
                        Files::deleteIfExists,
                        path -> {
                            final var attributes = original.attributes(path);
                            if (path.equals(central)
                                    && "carried"
                                            .equals(
                                                    f.json(FollowFixture.ORG + "central/alpha.json")
                                                            .get("state"))) {
                                assertThat((int) attributes.get("mode") & 0001)
                                        .as(
                                                "old carried progress stays unreachable until replacement succeeds")
                                        .isZero();
                            }
                            return attributes;
                        },
                        original::owner);
        new FollowProjects(
                        f.context(),
                        (origin, token) -> {
                            throw new AssertionError();
                        },
                        () -> HostJson.object(f.progress()))
                .measure(HostJson.object(f.applied()));
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .containsEntry("state", "waiting-for-token");
    }

    // Refreshing one distance must not erase another project's carrying decision or token action.
    @Test
    void aStandaloneMeasurementKeepsOtherProjectsProgress() throws Exception {
        f.forge();
        f.answer.put("projects", List.of(f.project(), FollowFixture.project("beta")));
        f.run();
        final Path beta = f.path(FollowFixture.ORG + "central/beta.json");
        final byte[] before = Files.readAllBytes(beta);
        new ProjectMeasurements(f.project.files, f.runtime, f.clock).measure("forge", "alpha");
        assertThat(beta).exists();
        assertThat(Files.readAllBytes(beta)).isEqualTo(before);
    }

    // Grouped repository reasons must not make an ordinary waiting publication unreadable.
    @Test
    void aWaitingPublicationBoundsReasonsAndKeepsEveryRepositoryStatus() throws Exception {
        f.migrated();
        final var repositories = new LinkedHashMap<String, Object>();
        for (int i = 0; i < 18; i++) {
            repositories.put(
                    "repository-" + i,
                    fields(
                            "review",
                            "required",
                            "central",
                            "https://forge.example.org/acme/repository-" + i + ".git"));
        }
        f.verified.put("repositories", repositories);
        f.run();
        final var answer = f.json(FollowFixture.ORG + "central/alpha.json");
        assertThat(answer).containsEntry("state", "waiting-for-token");
        assertThat(answer.get("why")).asString().isNotEmpty().hasSizeLessThanOrEqualTo(200);
        assertThat(answer.get("host_repositories")).asList().hasSize(18);
    }

    // A standalone distance refresh must not erase the host's withholding state.
    @Test
    void aStandaloneMeasurementKeepsPublishedWaitingProgress() throws Exception {
        f.migrated();
        f.verified.put(
                "repositories",
                fields(
                        "extra",
                        fields(
                                "review",
                                "required",
                                "central",
                                "https://forge.example.org/acme/extra.git")));
        f.run();
        new ProjectMeasurements(f.project.files, f.runtime, f.clock).measure("forge", "alpha");
        assertThat(f.json(FollowFixture.ORG + "central/alpha.json"))
                .containsEntry("state", "waiting-for-token");
    }

    @Test
    void aHostWithoutServicesCarriesItsProjectWithoutAForgeOrGate() throws Exception {
        f.run();
        assertThat(f.item()).containsEntry("state", "carried");
        assertThat(f.commands).noneMatch(a -> a.contains("podman"));
    }

    @Test
    void aNewForgeProjectRegistersItsCurrentProjectAdminAndWaitsForAToken() throws Exception {
        f.forge();
        f.run();
        assertThat(f.read("/etc/porelo-host/projects/alpha.conf"))
                .contains("admin=bob", "signed_by=" + FollowFixture.key(2));
        assertThat(f.item()).containsEntry("state", "waiting-for-token");
        assertThat(f.project.centralCalls).isEmpty();
    }

    @Test
    void aPhysicalProjectRecordPreventsDuplicateRegistration() throws Exception {
        f.forge();
        f.run();
        final long count =
                f.project.calls.stream()
                        .filter(
                                call ->
                                        call.method().equals("POST")
                                                && call.path().endsWith("/orgs"))
                        .count();
        f.run();
        assertThat(
                        f.project.calls.stream()
                                .filter(
                                        call ->
                                                call.method().equals("POST")
                                                        && call.path().endsWith("/orgs")))
                .hasSize((int) count);
    }

    @Test
    void refreshCanRegisterAndMigrateBeforeTheFirstTimerPass() throws Exception {
        f.forge();
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.item()).containsEntry("migrated", true).containsEntry("state", "carried");
        assertThat(f.project.repositories).containsKey("alpha/code");
    }

    @Test
    void aRefreshAfterACompletedMigrationIsRefusedWithoutAMigrateCall() throws Exception {
        f.migrated();
        // Nothing waits once the migration is done, so the token is refused before any call.
        assertThatThrownBy(() -> f.refresh(ProjectFixture.CENTRAL_TOKEN))
                .hasMessageContaining("nothing on this host waits for a token");
        assertThat(f.project.calls)
                .noneMatch(call -> call.path().equals("/api/v1/admin/users/porelo-admin/repos"));
        assertThat(f.commands.toString() + f.journal).doesNotContain(ProjectFixture.CENTRAL_TOKEN);
    }

    @Test
    void timerPassesPreserveTheLastMigrationRefusalUntilRetrySucceeds() throws Exception {
        f.forge();
        // Central refuses the key itself, so the host carries none to take the project with.
        f.project.centralFailure =
                new org.fuin.porelo.build.api.ForgeAdminRefused(
                        org.fuin.porelo.build.api.ForgeAdminRefused.Reason.UNREACHABLE);
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        final Object refusal = f.item().get("migrate_refused");
        assertThat(refusal).isNotNull();
        f.run();
        assertThat(f.item()).containsEntry("migrate_refused", refusal);
        f.project.centralFailure = null;
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.item()).doesNotContainKey("migrate_refused");
    }

    @Test
    void anOldMigrationRefusalIsCombinedWithCurrentOrganizationReasons() throws Exception {
        f.forge();
        f.project.replies.put(
                "POST /admin/users/porelo-admin/repos", new ProjectFixture.Reply(503, null));
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        f.project().put("address", "bad-address");
        f.run();
        assertThat(f.item().get("why")).asString().contains("exit 69", "unusable address");
        f.write("/etc/porelo-host/forge.conf", "host=build-host\naccount=\n");
        f.run();
        assertThat(f.item()).doesNotContainKey("migrate_refused");
    }

    @Test
    void projectRegistrationRequiresAnAdminSigningKeyThatStandsNow() throws Exception {
        f.forge();
        row(((List<?>) f.project().get("signing_keys")).getFirst())
                .put("valid_until", "2026-11-03");
        f.run();
        assertThat(Files.exists(f.path("/etc/porelo-host/projects/alpha.conf"))).isFalse();
        assertThat(f.item().get("why")).asString().contains("no unlocked admin");
    }

    @Test
    void aBadAddressIsAProjectReasonAndDoesNotSpareARevokedCard() throws Exception {
        f.project().put("address", "bad");
        f.person(1).put("revoked", true);
        f.run();
        assertThat(new HostRecords(f.host).read().get("bob").locked()).isTrue();
        assertThat(publication()).containsEntry("address", null);
        assertThat(f.item().get("why")).asString().contains("unusable address");
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate", "members", "signing_keys", "repositories", "null"})
    void aMalformedNeighborCannotPreventAccessRemoval(String damage) throws Exception {
        final var beta = FollowFixture.project("beta");
        beta.put("members", List.of());
        if (damage.equals("duplicate")) {
            f.answer.put("projects", List.of(f.project(), beta, beta));
        } else if (damage.equals("null")) {
            f.answer.put("projects", Arrays.asList(f.project(), null));
        } else {
            beta.put(damage, "invalid");
            f.answer.put("projects", List.of(f.project(), beta));
        }
        f.person(1).put("revoked", true);
        f.run();
        assertThat(new HostRecords(f.host).read().get("bob").locked()).isTrue();
        assertThat(f.applied().get("project_refusals"))
                .asString()
                .contains(damage.equals("null") ? "a project" : "beta");
    }

    @Test
    void signersSeeOnlyTheAcceptedProjectContracts() throws Exception {
        f.answer.put("projects", Arrays.asList(f.project(), null));
        f.run();
        final int index =
                java.util.stream.IntStream.range(0, f.commands.size())
                        .filter(i -> f.commands.get(i).contains("signers"))
                        .findFirst()
                        .orElseThrow();
        final String credential =
                f.commands.get(index).stream()
                        .filter(a -> a.startsWith("LoadCredential=state:"))
                        .findFirst()
                        .orElseThrow();
        assertThat(credential).contains("porelo-org-signers");
        assertThat(f.read("/etc/porelo-host/signers/alpha.certifiers")).isNotEmpty();
    }

    @Test
    void projectPublicationUsesTheCentralNameUnderTheProjectsOrganization() throws Exception {
        f.migrated();
        f.run();
        assertThat(publication())
                .containsEntry("fetch_from", "http://127.0.0.1:3000/alpha/code.git");
        assertThat(row(publication().get("builds")))
                .containsEntry("adapter", "forgejo")
                .containsEntry("address", "http://127.0.0.1:3000/")
                .containsEntry("api", "http://127.0.0.1:3000/api/v1")
                .containsEntry("logs", "failure")
                .doesNotContainKey("credential")
                .doesNotContainKey("forge");
    }

    @Test
    void noCentralAddressMeansNoForgeCopyOrBuilds() throws Exception {
        f.migrated();
        f.run();
        f.project().put("address", null);
        f.run();
        assertThat(publication()).containsEntry("fetch_from", null).doesNotContainKey("builds");
    }

    @Test
    void anUnusableForgeNameLeavesTheCopyReadableWithoutBuilds() throws Exception {
        f.migrated();
        f.write(
                "/etc/porelo-host/forge.conf",
                "host=build-host\naccount=forge\nadapter=forgejo\ngit_port=3000\nname=\n");
        f.run();
        assertThat(publication())
                .containsEntry("fetch_from", "http://127.0.0.1:3000/alpha/code.git")
                .doesNotContainKey("builds");
        assertThat(f.journal.toString()).contains("no builds named");
    }

    // Harm: the builds of the host's forge are read with an adapter nobody named.
    @Test
    void theBuildsNameTheAdapterOfTheForgeFile() throws Exception {
        f.migrated();
        f.write(
                "/etc/porelo-host/forge.conf",
                "host=build-host\naccount=forge\nadapter=forge-a\ngit_port=3000\nname=forge.example.org\n");
        f.run();
        assertThat(row(publication().get("builds"))).containsEntry("adapter", "forge-a");
    }

    @Test
    void aForgeFileWithoutItsAdapterLeavesTheCopyReadableAndSaysWhatWritesIt() throws Exception {
        f.migrated();
        f.write(
                "/etc/porelo-host/forge.conf",
                "host=build-host\naccount=forge\ngit_port=3000\nname=forge.example.org\n");
        f.run();
        assertThat(publication())
                .containsEntry("fetch_from", "http://127.0.0.1:3000/alpha/code.git")
                .doesNotContainKey("builds");
        assertThat(f.journal.toString())
                .contains(
                        "no builds named",
                        "no valid adapter",
                        "install the forge again to write it");
    }

    // Harm: a host without a forge stops following because its file names no adapter.
    @Test
    void aHostWithoutAForgesAccountGoesOnFollowingWithoutAnAdapter() throws Exception {
        f.write("/etc/porelo-host/forge.conf", "host=build-host\naccount=\n");
        f.run();
        assertThat(Files.exists(f.path(FollowFixture.ORG + "projects/alpha.json"))).isTrue();
        assertThat(f.journal.toString()).doesNotContain("adapter");
    }

    @Test
    void aHostWithoutAForgePublishesOnlyCertifiers() throws Exception {
        f.run();
        assertThat(Files.exists(f.path("/etc/porelo-host/signers/alpha.allowed"))).isFalse();
        assertThat(f.read("/etc/porelo-host/signers/alpha.certifiers")).isNotEmpty();
    }

    @Test
    void aProjectWaitingForItsFirstMigrationStillPublishes() throws Exception {
        f.forge();
        f.run();
        assertThat(Files.exists(f.path(FollowFixture.ORG + "projects/alpha.json"))).isTrue();
        assertThat(f.item()).containsEntry("state", "waiting-for-token");
    }

    @Test
    void inProcessProjectRefusalsKeepTheirSafeDiagnosticAndOriginalExit() throws Exception {
        f.forge();
        f.project.replies.put(
                "POST /admin/users/porelo-admin/repos", new ProjectFixture.Reply(403, null));
        f.refresh(ProjectFixture.CENTRAL_TOKEN);
        assertThat(f.item().get("migrate_refused")).asString().contains("exit 65");
        assertThat(f.journal.toString()).contains("(exit 65)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo-host: SECRET", "porelo-host: x\u001bSECRET"})
    void aHelperCannotSmuggleTheCentralTokenInItsDiagnostic(String stderr) {
        assertThat(
                        FollowProjects.helperWords(
                                stderr.replace("SECRET", "private-token"),
                                fields("token", "private-token")))
                .isNull();
    }

    @Test
    void foreignDiagnosticLastLinesAreDiscarded() {
        assertThat(FollowProjects.helperWords("porelo-host: safe\nforeign diagnostic", null))
                .isNull();
    }

    @Test
    void helperWordsArePrintableAndBounded() {
        assertThat(FollowProjects.helperWords("porelo-host: \u001b" + "x".repeat(400), null))
                .hasSize(299)
                .doesNotContain("\u001b");
    }

    @Test
    void everyFollowSessionIncludesTheScopeForItsOwnDeletion() throws Exception {
        f.migrated();
        f.run();
        assertThat(f.commands.stream().filter(a -> a.contains("generate-access-token")))
                .allSatisfy(
                        a -> assertThat(a.get(a.indexOf("--scopes") + 1)).contains("write:admin"));
        assertThat(f.project.calls).anyMatch(call -> call.path().contains("/tokens?"));
    }
}
