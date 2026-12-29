package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.testing.OpeningRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sharing must not serve a role withdrawn after a waiter asked, or hide a failed check. */
@org.junit.jupiter.api.parallel.Isolated("Installs the process journal")
@org.junit.jupiter.api.parallel.Execution(org.junit.jupiter.api.parallel.ExecutionMode.SAME_THREAD)
class GitTreeSharingTest {
    @TempDir Path dir;
    private GitTreeFixture fixture;
    private final ProcessCommandRunner real = new ProcessCommandRunner();
    private final AtomicInteger fetches = new AtomicInteger();
    private final AtomicBoolean fail = new AtomicBoolean();
    private final AtomicBoolean silent = new AtomicBoolean();
    private final CommandRunner runner =
            new OpeningRunner(
                    real,
                    command -> {
                        if (command.arguments().contains("fetch")) {
                            fetches.incrementAndGet();
                            if (fail.get()) return new CommandResult(command, 1, "", "unreachable");
                        }
                        return real.run(command);
                    });

    @BeforeEach
    void organization() throws Exception {
        fixture = new GitTreeFixture(dir);
        fixture.found("owner");
        fixture.fileCard("owner");
        fixture.fileCard("member");
        fixture.makeProject("owner", "demo", "owner");
        fixture.addMember("owner", "demo", "member", "developer");
    }

    private IdentitySource identities() {
        return new IdentitySource() {
            @Override
            public Optional<String> question() {
                return Optional.of("directory-inputs");
            }

            @Override
            public Optional<Keys> keys(String login) {
                return silent.get()
                        ? Optional.empty()
                        : Optional.of(new Keys(List.of(fixture.key(login)), true));
            }

            @Override
            public Optional<Boolean> owns(String organization, String login) {
                return silent.get() ? Optional.empty() : Optional.of(login.equals("owner"));
            }

            @Override
            public Optional<String> cannotSay() {
                return silent.get() ? Optional.of("rate limited") : Optional.empty();
            }
        };
    }

    private GitTreeStore store(CommandRunner commands) {
        return GitTreeStore.at(
                commands,
                dir.resolve("organization").toString(),
                "acme",
                "forge.example",
                FetchAccess.NONE,
                dir.resolve("state"));
    }

    @Test
    void twoWaitersBehindACheckFetchOnceMoreAndBothLoseTheRemovedMember() throws Exception {
        final GitTreeStore store = store(runner);
        store.read(identities());
        fetches.set(0);
        final CountDownLatch fetched = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final CountDownLatch admitted = new CountDownLatch(2);
        final AtomicBoolean blocked = new AtomicBoolean();
        final CommandRunner blocking =
                new OpeningRunner(
                        runner,
                        command -> {
                            final CommandResult result = runner.run(command);
                            if (command.arguments().contains("fetch")
                                    && blocked.compareAndSet(false, true)) {
                                fetched.countDown();
                                await(resume);
                            }
                            return result;
                        });
        final IdentitySource base = identities();
        final java.util.Set<Thread> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final IdentitySource waiter =
                named(
                        base,
                        () -> {
                            if (seen.add(Thread.currentThread())) admitted.countDown();
                            return base.question();
                        });
        final List<String> logged =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        try (var journal =
                        org.fuin.porelo.core.process.StepLog.install(
                                org.fuin.porelo.core.process.StepLog.of("porelo", logged::add));
                var workers = Executors.newFixedThreadPool(3)) {
            final var holder =
                    workers.submit(() -> store(blocking).refresh(base, () -> true).orElseThrow());
            try {
                await(fetched);
                final var one = workers.submit(() -> timedRefresh(store, waiter));
                final var two = workers.submit(() -> timedRefresh(store, waiter));
                await(admitted);
                fixture.removeMember("owner", "demo", "member");
                resume.countDown();
                assertThat(holder.get(30, TimeUnit.SECONDS).isProjectMember("demo", "member"))
                        .isPresent();
                final OrganizationQuestions answer = one.get(30, TimeUnit.SECONDS);
                assertThat(answer.isProjectMember("demo", "member")).isEmpty();
                assertThat(two.get(30, TimeUnit.SECONDS)).isEqualTo(answer);
                assertThat(fetches.get())
                        .as("one running check and one shared replacement")
                        .isEqualTo(2);
            } finally {
                resume.countDown();
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aCompleteDecisionReadCanAnswerAnEarlierAdmittedRefreshButReadAlwaysFetches(
            boolean refusedPath) throws Exception {
        final GitTreeStore store = store(runner);
        store.read(identities());
        fetches.set(0);
        final CountDownLatch admitted = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicBoolean first = new AtomicBoolean(true);
        final IdentitySource source =
                named(
                        identities(),
                        () -> {
                            if (first.getAndSet(false)) {
                                admitted.countDown();
                                await(resume);
                            }
                            return Optional.of("directory-inputs");
                        });
        try (var workers = Executors.newSingleThreadExecutor()) {
            final var waiter =
                    workers.submit(() -> store.refresh(source, () -> true).orElseThrow());
            try {
                await(admitted);
                if (refusedPath) fixture.developerNobodyAllowed("member", "demo", "outsider");
                final OrganizationQuestions answer = store.read(identities());
                if (refusedPath) assertThat(answer.getRefusals()).isNotEmpty();
                resume.countDown();
                assertThat(waiter.get(30, TimeUnit.SECONDS)).isEqualTo(answer);
                assertThat(fetches.get()).isEqualTo(1);
                store.read(identities());
                assertThat(fetches.get()).as("decisions never consume a receipt").isEqualTo(2);
            } finally {
                resume.countDown();
            }
        }
    }

    @Test
    void failedAndIncompleteChecksLeaveNoCompletionForTheNextReader() throws Exception {
        final GitTreeStore store = store(runner);
        silent.set(true);
        assertThat(store.refresh(identities(), () -> true).orElseThrow().whole())
                .as("nobody vouched for the founding")
                .isFalse();
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
        silent.set(false);
        store.read(identities());
        assertThat(Files.readString(dir.resolve("state/checks.json"))).contains("done");
        fail.set(true);
        assertThatThrownBy(() -> store.refresh(identities(), () -> true))
                .isInstanceOf(IOException.class);
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
        fail.set(false);
        fixture.fileCard("newcomer");
        silent.set(true);
        store.refresh(identities(), () -> true);
        assertThat(Files.readString(dir.resolve("state/checks.json")))
                .as("the forge said nothing of the new card, and may say it to the next reader")
                .doesNotContain("done");
        silent.set(false);
        final int before = fetches.get();
        assertThat(store.refresh(identities(), () -> true).orElseThrow().whole()).isTrue();
        assertThat(fetches.get()).isEqualTo(before + 1);
    }

    @Test
    void warningsAndUnidentifiableOrChangedIdentityInputsNeverPublish() throws Exception {
        final GitTreeStore store = store(runner);
        final IdentitySource base = identities();
        store.read(named(base, Optional::empty));
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
        Files.writeString(dir.resolve("state/trust-record.json"), "not a record");
        assertThat(store.refresh(base, () -> true).orElseThrow().getWarnings()).isNotEmpty();
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
        final AtomicInteger calls = new AtomicInteger();
        store.refresh(
                named(
                        base,
                        () -> calls.incrementAndGet() == 1 ? base.question() : Optional.empty()),
                () -> true);
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
    }

    @Test
    void aRecordWhoseBytesChangedAfterTheCheckCannotBeTaken() throws Exception {
        final GitTreeStore store = store(runner);
        store.read(identities());
        fetches.set(0);
        final CountDownLatch admitted = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicBoolean first = new AtomicBoolean(true);
        final IdentitySource source =
                named(
                        identities(),
                        () -> {
                            if (first.getAndSet(false)) {
                                admitted.countDown();
                                await(resume);
                            }
                            return Optional.of("directory-inputs");
                        });
        try (var workers = Executors.newSingleThreadExecutor()) {
            final var waiter = workers.submit(() -> store.refresh(source, () -> true));
            try {
                await(admitted);
                store.read(identities());
                Files.writeString(
                        dir.resolve("state/trust-record.json"),
                        "\n",
                        java.nio.file.StandardOpenOption.APPEND);
                resume.countDown();
                assertThat(waiter.get(30, TimeUnit.SECONDS)).isPresent();
                assertThat(fetches.get()).isEqualTo(2);
            } finally {
                resume.countDown();
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"organization", "forge", "identity"})
    void aDifferentOrganizationForgeOrIdentityCannotTakeACompletedCheck(String changed)
            throws Exception {
        final GitTreeStore store = store(runner);
        store.read(identities());
        final CountDownLatch admitted = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicBoolean first = new AtomicBoolean(true);
        final IdentitySource source =
                named(
                        identities(),
                        () -> {
                            if (first.getAndSet(false)) {
                                admitted.countDown();
                                await(resume);
                            }
                            return Optional.of(
                                    changed.equals("identity")
                                            ? "another-directory"
                                            : "directory-inputs");
                        });
        final GitTreeStore other =
                GitTreeStore.at(
                        runner,
                        dir.resolve("organization").toString(),
                        changed.equals("organization") ? "other" : "acme",
                        changed.equals("forge") ? "other.example" : "forge.example",
                        FetchAccess.NONE,
                        dir.resolve("state"));
        fetches.set(0);
        try (var workers = Executors.newSingleThreadExecutor()) {
            final var waiter = workers.submit(() -> other.refresh(source, () -> true));
            try {
                await(admitted);
                store.read(identities());
                resume.countDown();
                waiter.get(30, TimeUnit.SECONDS);
                assertThat(fetches.get()).isEqualTo(2);
            } finally {
                resume.countDown();
            }
        }
    }

    private static OrganizationQuestions timedRefresh(GitTreeStore store, IdentitySource source) {
        final var answer = new java.util.concurrent.atomic.AtomicReference<OrganizationQuestions>();
        org.fuin.porelo.core.process.ReadTimings.command(
                () -> {
                    try {
                        answer.set(store.refresh(source, () -> true).orElseThrow());
                        return 0;
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                });
        return java.util.Objects.requireNonNull(answer.get());
    }

    @Test
    void aQuestionThatChangesWhenTheSourceIsAskedCannotPublish() throws Exception {
        final AtomicBoolean asked = new AtomicBoolean();
        final IdentitySource base = identities();
        final IdentitySource source =
                new IdentitySource() {
                    @Override
                    public Optional<String> question() {
                        return asked.get()
                                ? Optional.empty()
                                : Optional.of("configured-credential");
                    }

                    @Override
                    public Optional<Keys> keys(String login) {
                        asked.set(true);
                        return base.keys(login);
                    }

                    @Override
                    public Optional<Boolean> owns(String org, String login) {
                        asked.set(true);
                        return base.owns(org, login);
                    }
                };
        assertThat(store(runner).refresh(source, () -> true)).isPresent();
        assertThat(asked.get()).isTrue();
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
    }

    @Test
    void statelessAndRevisionAndCheckoutReadsDoNotPublishARefreshResult() throws Exception {
        final GitTreeStore transientStore =
                new GitTreeStore(
                        runner,
                        dir.resolve("organization").toString(),
                        "acme",
                        "forge.example",
                        FetchAccess.NONE,
                        null);
        transientStore.refresh(identities(), () -> true);
        transientStore.refresh(identities(), () -> true);
        assertThat(fetches.get()).isEqualTo(2);
        assertThat(Files.exists(dir.resolve("state/checks.json"))).isFalse();
        final GitTreeStore kept = store(runner);
        final String revision = kept.read(identities()).revision();
        kept.read(identities(), java.util.Objects.requireNonNull(revision));
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
        kept.readCheckout(dir.resolve("organization"), identities());
        assertThat(Files.readString(dir.resolve("state/checks.json"))).doesNotContain("done");
    }

    private static IdentitySource named(
            IdentitySource base, java.util.function.Supplier<Optional<String>> question) {
        return new IdentitySource() {
            @Override
            public Optional<String> question() {
                return question.get();
            }

            @Override
            public Optional<Keys> keys(String login) {
                return base.keys(login);
            }

            @Override
            public Optional<Boolean> owns(String organization, String login) {
                return base.owns(organization, login);
            }
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
