package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.PushJudgementTest.*;
import static org.fuin.porelo.host.PushRequestTest.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Guards checked host paths, confinement, and durable arrivals with a synthetic installed tree. */
class HostPushAdapterTest {
    @TempDir Path directory;
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-10-30T12:00:00Z"), ZoneOffset.UTC);

    final class Fixture {
        final HostReadFixture tree;
        final List<List<String>> calls = new ArrayList<>();
        final List<List<String>> acls = new ArrayList<>();
        final java.util.Map<String, Long> members =
                new java.util.LinkedHashMap<>(java.util.Map.of("alice", 1001L));
        final long uid = ((Number) Files.getAttribute(directory, "unix:uid")).longValue();
        long accountUid = uid;
        final String home = "/home/forge";
        final Path quarantine;
        final HostPush push;
        final ProjectArrivals publications;
        final ProjectRuntime runtime;
        boolean aclFails;
        boolean aclError;
        HostPrograms.Result answer = accepted();
        java.util.function.Function<List<String>, HostPrograms.Result> verifier = argv -> answer;
        final List<Duration> timeouts = new ArrayList<>();
        long verifierSeconds = 280;
        String absent = "";
        final java.io.StringWriter errors = new java.io.StringWriter();
        Runnable inspect = () -> {};

        Fixture() throws Exception {
            tree = new HostReadFixture(directory.resolve("root"));
            tree.put("/etc/porelo-host/forge.conf", "account=forge\n");
            tree.put(
                    "/etc/porelo-host/projects/alpha.conf",
                    "admin=alice\nsigned_by="
                            + HostReadFixture.KEY
                            + "\npublisher=porelo-publisher-alpha\n");
            tree.put("/etc/subuid", "forge:100000:65536\n");
            tree.put("/etc/ssh/porelo-revoked.krl", "fixture KRL");
            tree.put("/etc/porelo-host/signers/alpha.allowed", "allowed\n");
            tree.put("/etc/porelo-host/signers/alpha.certifiers", "certifiers\n");
            tree.put(
                    "/etc/porelo-host/organization/applied.json",
                    "{\"revoked\":[],\"persons\":[{\"login\":\"alice\",\"revoked\":false,\"expires\":null},{\"login\":\"bob\",\"revoked\":false,\"expires\":null}],\"projects\":[{\"project\":\"alpha\",\"members\":[{\"login\":\"alice\",\"locked\":false}]}]}");
            tree.person("alice", "member=alpha developer\n", "");
            quarantine =
                    tree.path(
                            home
                                    + "/.local/share/containers/storage/volumes/forgejo-data/_data/"
                                    + QUARANTINE.substring("/var/lib/gitea/".length()));
            Files.createDirectories(quarantine);
            final ProjectRuntime.Commands commands =
                    (argv, input, env, timeout) -> {
                        assertThat(env)
                                .as("caller environment never reaches host programs")
                                .isEqualTo(
                                        argv.getFirst().equals("/usr/bin/setfacl")
                                                        || argv.getFirst().equals("/usr/bin/getent")
                                                                && !argv.getLast().equals("forge")
                                                ? ProjectRuntime.SAFE_ENV
                                                : HostPrograms.ENVIRONMENT);
                        if (argv.getFirst().equals("/usr/bin/getent")) {
                            if (members.containsKey(argv.getLast()))
                                return new HostPrograms.Result(
                                        0,
                                        argv.getLast()
                                                + ":x:"
                                                + members.get(argv.getLast())
                                                + ":1001::/home/member:/bin/sh\n");
                            assertThat(argv)
                                    .as("the service account comes from forge.conf")
                                    .containsExactly("/usr/bin/getent", "passwd", "forge");
                            return new HostPrograms.Result(
                                    0,
                                    "forge:x:"
                                            + accountUid
                                            + ":"
                                            + accountUid
                                            + "::"
                                            + home
                                            + ":/bin/sh\n");
                        }
                        if (argv.getFirst().equals("/usr/bin/setfacl")) {
                            if (aclError) throw new AssertionError("injected ACL error");
                            if (aclFails) return new HostPrograms.Result(1, "");
                            final Path staged = Path.of(argv.getLast());
                            assertThat((int) Files.getAttribute(staged, "unix:mode") & 0777)
                                    .as("an unpublished arrival starts private")
                                    .isEqualTo(0600);
                            acls.add(List.copyOf(argv));
                            Files.setAttribute(staged, "unix:mode", 0640);
                            return new HostPrograms.Result(0, "");
                        }
                        calls.add(List.copyOf(argv));
                        timeouts.add(timeout);
                        if (timeouts.size() == 1)
                            assertThat(timeout)
                                    .as("a verifier must not outlive the hook")
                                    .isEqualTo(Duration.ofSeconds(verifierSeconds));
                        else
                            assertThat(timeout)
                                    .as("a second check gets only what the first one left")
                                    .isPositive()
                                    .isLessThan(timeouts.get(timeouts.size() - 2));
                        assertThat(new String(input, StandardCharsets.US_ASCII))
                                .as("the worker sees only hook refs")
                                .isEqualTo(line(OLD, NEXT, "refs/heads/main"));
                        inspect.run();
                        return verifier.apply(argv);
                    };
            runtime =
                    new ProjectRuntime(
                            tree.files(),
                            commands,
                            name -> {
                                if (name.equals(absent))
                                    throw new HostRefusal(
                                            69, name + " is missing from the fixed PATH");
                                return Path.of(name).isAbsolute()
                                        ? Path.of(name)
                                        : Path.of("/usr/bin", name);
                            },
                            LocalForge::new,
                            (argv, input, output, env, timeout) -> {
                                final var result =
                                        commands.run(argv, input.readAllBytes(), env, timeout);
                                if (result.exitCode() == 0 || !result.output().isEmpty()) {
                                    try {
                                        final var answer =
                                                HostJson.object(HostJson.parse(result.output()));
                                        for (Object row : HostJson.array(answer.get("commits")))
                                            output.write(
                                                    (HostJson.write(row) + "\n")
                                                            .getBytes(StandardCharsets.UTF_8));
                                        output.write(
                                                (HostJson.write(
                                                                        HostJson.fields(
                                                                                "accepted",
                                                                                        answer.get(
                                                                                                "accepted"),
                                                                                "checked_at",
                                                                                        answer.get(
                                                                                                "checked_at"),
                                                                                "count",
                                                                                        HostJson
                                                                                                .array(
                                                                                                        answer
                                                                                                                .get(
                                                                                                                        "commits"))
                                                                                                .size(),
                                                                                "reason", ""))
                                                                + "\n")
                                                        .getBytes(StandardCharsets.UTF_8));
                                    } catch (IllegalArgumentException ex) {
                                        output.write(
                                                result.output().getBytes(StandardCharsets.UTF_8));
                                    }
                                }
                                return new HostPrograms.Result(
                                        result.exitCode(), "", result.error());
                            });
            push =
                    new HostPush(
                            tree.files(), runtime, CLOCK, new java.io.PrintWriter(errors, true));
            publications = new ProjectArrivals(tree.files().projects(), runtime, CLOCK);
        }

        String serve(byte[] request, long peer) throws Exception {
            timeouts.clear();
            final var output = new ByteArrayOutputStream();
            push.serve(new ByteArrayInputStream(request), output, peer);
            return output.toString(StandardCharsets.UTF_8);
        }

        Path ledger() {
            return tree.path("/var/lib/porelo-host/arrivals/alpha/app.jsonl");
        }
    }

    @Test
    void theVerifierAndParentDeadlinesDoubleWithTheHostsMachinesFactor() throws Exception {
        final var f = new Fixture();
        f.verifierSeconds = 560;
        final var scaled =
                f.runtime.limited(
                        org.fuin.porelo.wire.LimitFactors.parse("machines=2.0,services=3.0"));
        final var push = new HostPush(f.tree.files(), scaled, CLOCK);
        final var output = new ByteArrayOutputStream();
        push.serve(new ByteArrayInputStream(request(BODY)), output, f.accountUid);
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("200 OK");
        assertThat(f.calls)
                .singleElement()
                .satisfies(argv -> assertThat(argv).contains("RuntimeMaxSec=540"));
    }

    @Test
    void aJudgedPushPublishesItsCompleteLedgerForOnlyTheProjectsUnlockedMembers() throws Exception {
        // Private-only arrivals hide judged work; broad or writable publications leak or forge it.
        final var f = new Fixture();
        final var applied =
                HostJson.object(
                        HostJson.parse(
                                f.tree.files()
                                        .read(
                                                f.tree.path(
                                                        "/etc/porelo-host/organization/applied.json"))));
        final var people = new ArrayList<Object>();
        final var members = new ArrayList<Object>();
        for (String login :
                List.of(
                        "alice",
                        "locked",
                        "pending",
                        "expired",
                        "revoked",
                        "departed",
                        "cardrevoked",
                        "cardexpired",
                        "personlocked",
                        "foreign")) {
            f.members.put(login, 1001L + people.size());
            f.tree.person(
                    login,
                    "member=alpha developer\n",
                    login.equals("pending") ? "lock=pending\n" : "");
            final var person =
                    HostJson.fields(
                            "login",
                            login,
                            "revoked",
                            login.equals("cardrevoked"),
                            "expires",
                            login.equals("cardexpired") ? "2026-10-30" : null);
            people.add(person);
            if (!login.equals("foreign"))
                members.add(HostJson.fields("login", login, "locked", login.equals("locked")));
            if (login.equals("expired") || login.equals("personlocked")) {
                final Path path = f.tree.path("/etc/porelo-host/people/" + login + ".conf");
                Files.writeString(
                        path,
                        Files.readString(path)
                                .replace(
                                        "expires=",
                                        login.equals("expired") ? "expires=2026-10-30" : "expires=")
                                .replace("locked=false", "locked=" + login.equals("personlocked")));
            }
        }
        people.removeIf(value -> "departed".equals(HostJson.object(value).get("login")));
        applied.put("persons", people);
        applied.put("revoked", List.of("revoked"));
        applied.put(
                "projects",
                List.of(
                        HostJson.fields("project", "alpha", "members", members),
                        HostJson.fields(
                                "project",
                                "beta",
                                "members",
                                List.of(HostJson.fields("login", "foreign", "locked", false)))));
        f.tree.put("/etc/porelo-host/organization/applied.json", HostJson.write(applied));
        for (int i = 0; i < 2; i++) {
            assertThat(f.serve(request(BODY), f.uid))
                    .as("publication precedes success")
                    .startsWith("HTTP/1.1 200 OK");
            final Path published =
                    f.tree.path("/etc/porelo-host/organization/arrivals/alpha/app.jsonl");
            assertThat(published).as("a judged push must publish a member-readable file").exists();
            assertThat(Files.readString(published))
                    .as("the publication preserves every recorded judgement")
                    .isEqualTo(Files.readString(f.ledger()));
            assertThat(Files.readAllLines(published))
                    .as("later pushes preserve earlier arrivals")
                    .hasSize(i + 1);
            assertThat(Files.getAttribute(published, "unix:uid"))
                    .as("the creating root owns the published inode")
                    .isEqualTo(Files.getAttribute(f.ledger(), "unix:uid"));
            assertThat((int) Files.getAttribute(published, "unix:mode") & 0777)
                    .as("ACL readers cannot write and other accounts cannot read")
                    .isEqualTo(0640);
            assertThat(f.acls.getLast().subList(0, 3))
                    .as("the existing named-user ACL grants only the eligible uid")
                    .containsExactly("/usr/bin/setfacl", "--modify", "user:1001:r--");
            for (Path parent = published.getParent();
                    parent.startsWith(f.tree.path("/etc/porelo-host"));
                    parent = parent.getParent())
                assertThat((int) Files.getAttribute(parent, "unix:mode") & 0777)
                        .as("members must traverse the complete published path")
                        .isEqualTo(0711);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedAclPublicationRefusesThePushAndRemovesTheStaleAnswer(boolean existing)
            throws Exception {
        // A failed publication must not vouch for an old snapshot after recording a newer push.
        final var f = new Fixture();
        final Path published =
                f.tree.put("/etc/porelo-host/organization/arrivals/alpha/app.jsonl", "old\n");
        final String before = "{\"verdict\":\"armed\",\"arrived\":\"2026-10-30T12:00:00Z\"}\n";
        if (existing) f.tree.put("/var/lib/porelo-host/arrivals/alpha/app.jsonl", before);
        f.aclFails = true;
        assertThat(f.serve(request(BODY), f.uid))
                .as("ACL failure cannot report an accepted publication")
                .startsWith("HTTP/1.1 500 Internal Server Error");
        assertThat(published).as("failure leaves no stale successful answer").doesNotExist();
        if (existing)
            assertThat(Files.readString(f.ledger()))
                    .as("the refused append preserves exactly the previous history")
                    .isEqualTo(before);
        else
            assertThat(f.ledger())
                    .as("a refused first append leaves no empty or accepted ledger")
                    .doesNotExist();
    }

    // An abrupt publisher failure cannot leave accepted provenance for a refused push.
    @Test
    void aPublisherErrorRollsBackThePrivateAppend() throws Exception {
        final var f = new Fixture();
        final String before = "{\"verdict\":\"armed\",\"arrived\":\"2026-10-30T12:00:00Z\"}\n";
        f.tree.put("/var/lib/porelo-host/arrivals/alpha/app.jsonl", before);
        f.aclError = true;
        assertThatThrownBy(() -> f.serve(request(BODY), f.uid))
                .isInstanceOf(AssertionError.class)
                .hasMessage("injected ACL error");
        assertThat(Files.readString(f.ledger()))
                .as("an error rolls back to the original history")
                .isEqualTo(before);
    }

    // A writer waiting on a rolled-back inode must append to the recreated ledger.
    @Test
    void anUnlinkedLedgerDescriptorCannotHideANewAcceptedPush() throws Exception {
        final var f = new Fixture();
        final var replaced = new java.util.concurrent.atomic.AtomicBoolean();
        f.tree.afterAttributes =
                path -> {
                    try {
                        if (path.toString().startsWith("/proc/self/fd/")
                                && Files.exists(f.ledger())
                                && Files.isSameFile(path, f.ledger())
                                && replaced.compareAndSet(false, true)) {
                            Files.move(f.ledger(), f.ledger().resolveSibling("unlinked"));
                            Files.writeString(
                                    f.ledger(),
                                    "{\"verdict\":\"armed\",\"arrived\":\"2026-10-30T12:00:00Z\"}\n");
                            Files.setAttribute(f.ledger(), "unix:mode", 0600);
                        }
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        assertThat(f.serve(request(BODY), f.uid)).startsWith("HTTP/1.1 200");
        assertThat(replaced).isTrue();
        assertThat(Files.readAllLines(f.ledger()))
                .as("the current ledger holds the accepted push after its armed row")
                .hasSize(2);
        assertThat(Files.readString(f.ledger())).contains("accepted");
    }

    @Test
    void followRebuildsExistingLedgersWithCurrentReadersAndPrunesDepartedProjects()
            throws Exception {
        // Revoked members must lose old snapshots even when no subsequent push arrives.
        final var f = new Fixture();
        final Path ledger =
                f.tree.put(
                        "/var/lib/porelo-host/arrivals/alpha/app.jsonl",
                        "{\"verdict\":\"armed\",\"arrived\":\"2026-11-09T10:00:00Z\"}\n");
        final Path old =
                f.tree.put("/etc/porelo-host/organization/arrivals/departed/app.jsonl", "old\n");
        f.publications.prepare(List.of("alpha"));
        final Path published =
                f.tree.path("/etc/porelo-host/organization/arrivals/alpha/app.jsonl");
        assertThat(published)
                .as("follow upgrades existing ledgers without waiting for a push")
                .exists();
        assertThat(Files.readString(published))
                .as("arming history survives publication")
                .isEqualTo(Files.readString(ledger));
        assertThat(old).as("departed projects cannot retain readable history").doesNotExist();
        f.tree.put(
                "/etc/porelo-host/organization/applied.json",
                "{\"revoked\":[],\"persons\":[{\"login\":\"alice\",\"revoked\":false,\"expires\":null},{\"login\":\"bob\",\"revoked\":false,\"expires\":null}],\"projects\":[{\"project\":\"alpha\",\"members\":[]}]}");
        f.publications.prepare(List.of("alpha"));
        assertThat((int) Files.getAttribute(published, "unix:mode") & 0777)
                .as("replacing the inode revokes all former named-user readers")
                .isEqualTo(0600);
    }

    @Test
    void failedReaderResolutionRevokesEveryOldPublicationBeforeItCanFail() throws Exception {
        // Failure to resolve a current account must not preserve access for removed members.
        final var f = new Fixture();
        final Path old =
                f.tree.put("/etc/porelo-host/organization/arrivals/alpha/app.jsonl", "old\n");
        f.tree.put("/var/lib/porelo-host/arrivals/alpha/app.jsonl", "old\n");
        f.tree.put("/etc/porelo-host/organization/applied.json", "{}");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> f.publications.prepare(List.of("alpha")))
                .as("unreadable membership is refused")
                .isInstanceOf(HostRefusal.class);
        assertThat(old)
                .as("old access is revoked before resolving replacement readers")
                .doesNotExist();
    }

    @Test
    void anUnrelatedPushCannotReopenReadersLeftByFailedRevocation() throws Exception {
        // Reopening a failed cleanup would give removed members their old read ACLs back.
        final var f = new Fixture();
        final Path broken =
                f.tree.put("/etc/porelo-host/organization/arrivals/a-broken/app.jsonl", "old\n");
        f.tree.put("/etc/porelo-host/organization/arrivals/beta/app.jsonl", "old\n");
        final Path shared = f.tree.path("/etc/porelo-host/organization/arrivals");
        final var files =
                new ProjectFiles(
                        f.tree.root,
                        (int) Files.getAttribute(f.tree.root, "unix:uid"),
                        path -> {
                            if (path.equals(broken))
                                throw new IOException("injected deletion failure");
                            Files.deleteIfExists(path);
                        });
        assertThatThrownBy(() -> new ProjectArrivals(files, f.runtime).prepare(List.of("alpha")))
                .as("the cleanup failure is reported")
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("IOException");
        final String previous = "{\"verdict\":\"armed\",\"arrived\":\"2026-10-30T12:00:00Z\"}\n";
        f.tree.put("/var/lib/porelo-host/arrivals/alpha/app.jsonl", previous);
        assertThat(f.serve(request(BODY), f.uid))
                .as("closed publication refuses the push")
                .startsWith("HTTP/1.1 500");
        assertThat(f.errors.toString()).contains("arrivals publication remains closed");
        assertThat(Files.readString(f.ledger()))
                .as("a refused push leaves exactly the previous history")
                .isEqualTo(previous);
        assertThat((int) Files.getAttribute(shared, "unix:mode") & 0001)
                .as("a later push must not reopen a failed revocation")
                .isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aBoundOnReadingNeverPreventsPublishingFurtherJudgements(boolean follow) throws Exception {
        // A growing valid ledger must not permanently deny every future push or follow.
        final var f = new Fixture();
        final String row =
                ProjectRecords.pythonJson(verified(accepted()).entries().getFirst(), true) + "\n";
        final String history = row.repeat(16 * 1024 * 1024 / row.length() + 1);
        f.tree.put("/var/lib/porelo-host/arrivals/alpha/app.jsonl", history);
        if (follow) {
            final Throwable failure =
                    catchThrowable(
                            () -> {
                                final Path root =
                                        Files.createDirectories(directory.resolve("follow"));
                                Files.setAttribute(root, "unix:mode", 0700);
                                final var following = new FollowFixture(root);
                                following.forge();
                                following.write(
                                        "/var/lib/porelo-host/arrivals/alpha/app.jsonl", history);
                                new FollowPushes(
                                                new FollowContext(
                                                        following.host,
                                                        following.project.files,
                                                        following.runtime,
                                                        following.clock,
                                                        new java.io.PrintWriter(following.journal)))
                                        .arm("alpha", "forge", java.util.Set.of());
                                f.publications.prepare(List.of("alpha"));
                            });
            assertThat(failure)
                    .as("large recorded history must not prevent follow publication")
                    .isNull();
        } else {
            assertThat(f.serve(request(BODY), f.uid))
                    .as("large recorded history must not deny a new judged push")
                    .startsWith("HTTP/1.1 200 OK");
        }
        assertThat(
                        Files.mismatch(
                                f.ledger(),
                                f.tree.path(
                                        "/etc/porelo-host/organization/arrivals/alpha/app.jsonl")))
                .as("a large publication preserves the complete ledger")
                .isEqualTo(-1);
    }

    @Test
    void stagesCheckedFilesConfinesTheVerifierAndAppendsItsSignerDurablyBeforeAnswering()
            throws Exception {
        final var f = new Fixture();
        f.inspect =
                () -> {
                    try {
                        final var args = f.calls.getLast();
                        final String repository = f.quarantine.getParent().getParent().toString();
                        assertThat(args)
                                .as(
                                        "untrusted git runs as the forge, without network, writable host paths or home")
                                .contains(
                                        "User=forge",
                                        "PrivateNetwork=yes",
                                        "PrivateTmp=yes",
                                        "ProtectHome=tmpfs",
                                        "ProtectSystem=strict",
                                        "NoNewPrivileges=yes",
                                        "RuntimeMaxSec=270",
                                        "BindReadOnlyPaths=" + repository,
                                        "Environment=HOME=/tmp",
                                        "Environment=GIT_QUARANTINE_PATH=" + f.quarantine,
                                        "Environment=GIT_OBJECT_DIRECTORY=" + f.quarantine,
                                        "Environment=GIT_ALTERNATE_OBJECT_DIRECTORIES="
                                                + f.quarantine.getParent());
                        assertThat(args.getFirst())
                                .as("the worker launcher is checked through fixed PATH")
                                .isEqualTo("/usr/bin/systemd-run");
                        assertThat(args.subList(0, args.indexOf("commit")))
                                .as(
                                        "systemd-run hands the verifier's arguments on unexpanded, or refuses")
                                .contains("--expand-environment=no");
                        for (String property :
                                args.stream()
                                        .filter(
                                                value ->
                                                        value.contains("=")
                                                                && !value.startsWith("--"))
                                        .toList())
                            assertThat(args.get(args.indexOf(property) - 1))
                                    .as("systemd properties must not become command arguments")
                                    .isEqualTo("-p");
                        for (String name :
                                List.of("signers", "certifiers", "certificates", "revoked.krl")) {
                            final String value =
                                    args.stream()
                                            .filter(
                                                    arg ->
                                                            arg.startsWith(
                                                                    "LoadCredential=" + name + ":"))
                                            .findFirst()
                                            .orElseThrow();
                            final Path staged = Path.of(value.substring(value.indexOf(':') + 1));
                            assertThat((int) Files.getAttribute(staged, "unix:mode") & 0777)
                                    .as("staged trust material stays private")
                                    .isEqualTo(0600);
                            assertThat(Files.readString(staged))
                                    .as("the worker reads the checked files, without substitutions")
                                    .isEqualTo(
                                            switch (name) {
                                                case "signers" -> "allowed\n";
                                                case "certifiers" -> "certifiers\n";
                                                case "revoked.krl" -> "fixture KRL";
                                                default -> "";
                                            });
                        }
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        for (int index = 0; index < 2; index++) {
            assertThat(f.serve(request(BODY), f.uid))
                    .as("success is returned only after recording")
                    .endsWith("porelo: 1 new commit(s) judged and recorded\n")
                    .startsWith("HTTP/1.1 200 OK\r\n");
        }
        assertThat(Files.readAllLines(f.ledger()))
                .as("later pushes append without rewriting earlier arrivals")
                .hasSize(2);
        assertThat(HostJson.object(HostJson.parse(Files.readAllLines(f.ledger()).getFirst())))
                .as("the ledger carries verifiable provenance")
                .containsEntry("signer", commit().get("signer"));
        assertThat((int) Files.getAttribute(f.ledger(), "unix:mode") & 0777)
                .as("arrival records are root's alone")
                .isEqualTo(0600);
        try (var children = Files.list(f.tree.path("/run/porelo-host/push"))) {
            assertThat(children.toList())
                    .as("no per-push trust files survive the worker")
                    .isEmpty();
        }
    }

    @Test
    void aPushOfMoreThanTenThousandCommitsIsJudgedAndRecorded() throws Exception {
        final var f = new Fixture();
        final var rows = new ArrayList<Object>();
        for (int index = 1; index <= 10001; index++) {
            final var row = new java.util.LinkedHashMap<String, Object>(commit());
            row.put("commit", "%040x".formatted(index));
            rows.add(row);
        }
        f.answer =
                result(
                        java.util.Map.of(
                                "accepted",
                                true,
                                "checked_at",
                                "2026-10-30T12:00:00Z",
                                "commits",
                                rows));
        assertThat(f.serve(request(BODY), f.uid))
                .startsWith("HTTP/1.1 200 OK\r\n")
                .endsWith("porelo: 10001 new commit(s) judged and recorded\n");
        assertThat(Files.readAllLines(f.ledger())).hasSize(10001);
    }

    @Test
    void aPushsVerdictsAreStagedOnDiskAndNeverInRun() throws Exception {
        // /run is memory, and the verdicts grow with the number of commits a push brings.
        final var f = new Fixture();
        final List<Path> staged = new ArrayList<>();
        f.inspect =
                () -> {
                    try (var runs = Files.walk(f.tree.path("/run/porelo-host/push"))) {
                        assertThat(runs.map(each -> each.getFileName().toString()))
                                .as("only the worker's credentials lie in /run")
                                .doesNotContain("entries", "ids");
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    try (var disks = Files.list(f.tree.path("/var/lib/porelo-host/push"))) {
                        staged.addAll(
                                disks.map(each -> each.resolve("entries"))
                                        .filter(Files::exists)
                                        .toList());
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        assertThat(f.serve(request(BODY), f.uid)).startsWith("HTTP/1.1 200 OK\r\n");
        assertThat(staged).as("the worker's verdicts are staged on disk").hasSize(1);
        try (var left = Files.list(f.tree.path("/var/lib/porelo-host/push"))) {
            assertThat(left.toList()).as("the staged verdicts go with the push").isEmpty();
        }
    }

    /**
     * A killed porelo-host leaves its staged verdicts behind; a later judgement removes what is
     * older than its own deadline, never a concurrent push's, and says a removal that fails.
     */
    @Test
    void aJudgementSweepsStaleVerdictsOnlyAndSaysAFailedRemoval() throws Exception {
        final var f = new Fixture();
        assertThat(f.serve(request(BODY), f.uid)).startsWith("HTTP/1.1 200 OK\r\n");
        final Path root = f.tree.path("/var/lib/porelo-host/push");
        final Path stale = Files.createDirectory(root.resolve("verdicts.stale"));
        Files.writeString(stale.resolve("entries"), "left by a killed host\n");
        final Path fresh = Files.createDirectory(root.resolve("verdicts.fresh"));
        final Path stuck = Files.createDirectory(root.resolve("verdicts.stuck"));
        final Path locked = Files.createDirectory(stuck.resolve("locked"));
        Files.writeString(locked.resolve("entries"), "cannot go\n");
        final Path other = Files.createDirectory(root.resolve("other"));
        final Instant now = CLOCK.instant();
        for (Path each : List.of(stale, stuck, other))
            Files.setLastModifiedTime(
                    each, java.nio.file.attribute.FileTime.from(now.minusSeconds(281)));
        Files.setLastModifiedTime(
                fresh, java.nio.file.attribute.FileTime.from(now.minusSeconds(279)));
        Files.setAttribute(locked, "unix:mode", 0500);
        try {
            assertThat(f.serve(request(BODY), f.uid)).startsWith("HTTP/1.1 200 OK\r\n");
            assertThat(stale).as("older than the judgement's deadline").doesNotExist();
            assertThat(fresh).as("a concurrent push's, within its deadline").exists();
            assertThat(other).as("only staged verdicts are swept").exists();
            assertThat(f.errors.toString())
                    .as("a removal that fails is said in porelo-host's log")
                    .contains(stuck.getFileName().toString());
        } finally {
            Files.setAttribute(locked, "unix:mode", 0700);
        }
    }

    @Test
    void aStagedVerdictFolderThatCannotBeRemovedIsSaidInTheLog() throws Exception {
        final var f = new Fixture();
        final List<Path> locked = new ArrayList<>();
        f.inspect =
                () -> {
                    try (var disks = Files.list(f.tree.path("/var/lib/porelo-host/push"))) {
                        for (Path each : disks.toList()) {
                            final Path inner = Files.createDirectory(each.resolve("locked"));
                            Files.writeString(inner.resolve("file"), "cannot go\n");
                            Files.setAttribute(inner, "unix:mode", 0500);
                            locked.add(inner);
                        }
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        try {
            assertThat(f.serve(request(BODY), f.uid)).startsWith("HTTP/1.1 200 OK\r\n");
            assertThat(locked).hasSize(1);
            assertThat(f.errors.toString())
                    .as("the push's own staged verdicts that stay are said")
                    .contains(locked.getFirst().getParent().getFileName().toString());
        } finally {
            for (Path each : locked) Files.setAttribute(each, "unix:mode", 0700);
        }
    }

    @Test
    void checksThePeerBeforeReadingUntrustedHookBytes() throws Exception {
        final var f = new Fixture();
        assertThat(f.serve(new byte[0], f.uid + 1))
                .as("a non-forge peer is never treated as a hook")
                .startsWith("HTTP/1.1 403 Forbidden\r\n")
                .endsWith("porelo: only the forge's own hook asks for a push to be judged\n");
        assertThat(f.calls).as("peer refusal precedes git").isEmpty();
        assertThat(f.ledger()).as("peer refusal cannot record an arrival").doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git",
                "repositories",
                "alpha",
                "app.git",
                "objects",
                "tmp_objdir-incoming-AbC123"
            })
    void refusesEverySymlinkBetweenTheForgeHomeAndItsQuarantine(String segment) throws Exception {
        final var f = new Fixture();
        Path link = f.quarantine;
        while (!link.getFileName().toString().equals(segment)) link = link.getParent();
        final Path moved = link.resolveSibling(segment + ".real");
        Files.move(link, moved);
        Files.createSymbolicLink(link, moved);
        assertThat(f.serve(request(BODY), f.uid))
                .as("a link cannot replace the repository being judged")
                .startsWith("HTTP/1.1 403 Forbidden\r\n")
                .endsWith(
                        "porelo: the push's directory "
                                + link
                                + " is no directory of the forge's\n");
        assertThat(f.calls).as("no worker runs on substituted paths").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"objects", "alternates", "quarantine"})
    void refusesObjectPathsThatDoNotBelongToTheNamedRepository(String field) throws Exception {
        final var f = new Fixture();
        final String changed =
                BODY.replaceFirst("(?m)^" + field + " [^\n]+", field + " /elsewhere");
        final String reason =
                switch (field) {
                    case "objects" -> "the hook's object directory is not its quarantine";
                    case "alternates" -> "the hook's alternate objects are not this repository's";
                    default -> "the hook names no quarantine of this repository";
                };
        assertThat(f.serve(request(changed), f.uid))
                .as("object directories cannot escape the repository")
                .startsWith("HTTP/1.1 403 Forbidden\r\n")
                .endsWith("porelo: " + reason + "\n");
        assertThat(f.calls).as("invalid object paths never reach git").isEmpty();
    }

    @Test
    void acceptsGitsDotSegmentsWithoutAcceptingDotDot() throws Exception {
        final var f = new Fixture();
        assertThat(
                        f.serve(
                                request(
                                        BODY.replace(
                                                REPOSITORY + "/objects",
                                                REPOSITORY + "/./objects")),
                                f.uid))
                .as("git's dot spelling names the same objects")
                .startsWith("HTTP/1.1 200 OK");
        assertThat(
                        f.serve(
                                request(
                                        BODY.replace(
                                                REPOSITORY + "/objects",
                                                REPOSITORY + "/./objects/../objects")),
                                f.uid))
                .as("parent segments must not widen the worker's read paths")
                .startsWith("HTTP/1.1 403 Forbidden");
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo", "systemd-run", "krl", "certifiers"})
    void missingJudgementDependenciesReturnServerFailureWithoutRecording(String missing)
            throws Exception {
        final var f = new Fixture();
        if (missing.equals("krl")) Files.delete(f.tree.path("/etc/ssh/porelo-revoked.krl"));
        else if (missing.equals("certifiers"))
            Files.delete(f.tree.path("/etc/porelo-host/signers/alpha.certifiers"));
        else f.absent = missing;
        assertThat(f.serve(request(BODY), f.uid))
                .as("missing trust material never permits a push")
                .startsWith("HTTP/1.1 500 Internal Server Error\r\n");
        assertThat(f.calls).as("a missing dependency stops before verification").isEmpty();
        assertThat(f.ledger()).as("an unjudged push must not be recorded").doesNotExist();
    }

    @Test
    void anUnregisteredProjectsDeletionIsStillRefused() throws Exception {
        final var f = new Fixture();
        Files.delete(f.tree.path("/etc/porelo-host/projects/alpha.conf"));
        assertThat(f.serve(request(FIELDS + "\n\n" + line(OLD, ZERO, "refs/heads/old")), f.uid))
                .as("deletions must not bypass project registration")
                .endsWith("porelo: project alpha is not registered on this host\n");
    }

    @Test
    void failedSignaturesNeverReachTheArrivalLedger() throws Exception {
        final var f = new Fixture();
        f.answer = new HostPrograms.Result(65, "", NEXT + " carries no signature\n");
        assertThat(f.serve(request(BODY), f.uid))
                .as("the hook must see the signature refusal")
                .startsWith("HTTP/1.1 403 Forbidden")
                .endsWith("porelo: " + NEXT + " carries no signature\n");
        assertThat(f.ledger()).as("refused commits cannot become accepted arrivals").doesNotExist();
    }

    @Test
    void aLedgerSymlinkCannotRedirectAnAcceptedArrival() throws Exception {
        final var f = new Fixture();
        final Path other = f.tree.put("/other", "preserve\n");
        Files.createDirectories(f.ledger().getParent());
        Files.createSymbolicLink(f.ledger(), other);
        assertThat(f.serve(request(BODY), f.uid))
                .as("unsafe publication must refuse the push")
                .startsWith("HTTP/1.1 500 Internal Server Error");
        assertThat(Files.readString(other))
                .as("a forged ledger must never overwrite another file")
                .isEqualTo("preserve\n");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theContainerRootOwnsTheForgeVolumeWhetherSubuidNamesTheAccountOrItsUid(boolean numeric)
            throws Exception {
        final var f = new Fixture();
        f.accountUid = f.uid + 1;
        f.tree.put(
                "/etc/subuid",
                (numeric ? Long.toString(f.accountUid) : "forge") + ":" + f.uid + ":65536\n");
        assertThat(f.serve(request(BODY), f.accountUid))
                .as("podman's volume uid is the first subordinate uid")
                .startsWith("HTTP/1.1 200 OK");
        f.tree.put("/etc/subuid", "forge:" + (f.uid - 1) + ":65536\n");
        assertThat(f.serve(request(BODY), f.accountUid))
                .as("other uids in the range cannot substitute the pushed repository")
                .startsWith("HTTP/1.1 403 Forbidden")
                .contains("is no directory of the forge's");
    }

    @Test
    void onlyTheProjectsTaskCertificatesWithTwoDatesHoldingAtArrivalAreStaged() throws Exception {
        final var f = new Fixture();
        final var current =
                HostJson.object(
                        HostJson.parse(
                                HostReadFixture.task(
                                        "alice", "current", HostReadFixture.FINGERPRINT)));
        current.put("valid_after", "2026-10-30T12:00:00Z");
        current.put("valid_before", "2026-10-31T12:00:00Z");
        f.tree.put("/var/lib/porelo-host/tasks/alice/current.json", HostJson.write(current));
        for (String name : List.of("foreign", "ended", "future", "no-start")) {
            final var entry = new java.util.LinkedHashMap<>(current);
            entry.put("task", name);
            switch (name) {
                case "foreign" -> entry.put("principals", List.of("task:beta:foreign"));
                case "ended" -> entry.put("valid_before", "2026-10-30T12:00:00Z");
                case "future" -> entry.put("valid_after", "2026-10-30T12:00:01Z");
                default -> entry.put("valid_after", null);
            }
            f.tree.put("/var/lib/porelo-host/tasks/alice/" + name + ".json", HostJson.write(entry));
        }
        assertThat(f.push.certificates("alpha"))
                .as(
                        "an ended, future, undated or foreign task certificate cannot authorize this push")
                .isEqualTo(ProjectRecords.pythonJson(current, true) + "\n");
    }

    /**
     * Two thousand valid certificates, each with the longest release, are more than one credential
     * holds: a push whose commits carry their certificates is checked once with none of them, a
     * push with a commit by a task's plain key a second time with that key's record alone, and only
     * a push that itself needs more records than a credential holds is refused, saying why.
     */
    @Test
    void twoThousandCertificatesWithTheLongestReleaseNeverStopAPush() throws Exception {
        final var f = new Fixture();
        final String project = "p".repeat(40);
        final String login = "l".repeat(32);
        final String repository =
                "/var/lib/gitea/git/repositories/" + project + "/" + "r".repeat(100) + ".git";
        final List<String> names = new ArrayList<>();
        int room = KeyRelease.VALUE_MOST - "v1:cA::own:".length();
        while (room > 64) {
            final String prefix = "r" + names.size();
            names.add(prefix + "x".repeat(63 - prefix.length()));
            room -= 64;
        }
        if (room == 64) {
            names.add("y".repeat(62));
            room = 1;
        }
        names.add("z".repeat(room));
        assertThat(names).allMatch(name -> name.matches(Repository.NAME_PATTERN));
        assertThat(names.stream().mapToInt(String::length).max().orElseThrow()).isEqualTo(63);
        final KeyRelease release = new KeyRelease("p", "", names, false);
        assertThat(release.value()).hasSize(KeyRelease.VALUE_MOST);

        final Path ca = directory.resolve("certifier");
        sshKeygen("-q", "-t", "ed25519", "-N", "", "-f", ca.toString());
        final int count = 2000;
        final String[] tasks = new String[count];
        final String[] fingerprints = new String[count];
        final String[] entries = new String[count];
        final String[] certifier = new String[1];
        java.util.stream.IntStream.range(0, count)
                .parallel()
                .forEach(
                        index -> {
                            try {
                                final String number = Integer.toString(index);
                                final String task = "t".repeat(64 - number.length()) + number;
                                final Path publicKey = directory.resolve("task" + index + ".pub");
                                Files.writeString(
                                        publicKey, SigningKey.generate("").authorizedKeysLine());
                                sshKeygen(
                                        "-q",
                                        "-s",
                                        ca.toString(),
                                        "-I",
                                        "porelo task " + task + " by " + login,
                                        "-n",
                                        "task:" + project + ":" + task,
                                        "-V",
                                        "20261030000000Z:20261031000000Z",
                                        "-O",
                                        "extension:release@porelo=" + release.value(),
                                        publicKey.toString());
                                final SshCertificate certificate =
                                        SshCertificate.read(
                                                Files.readString(
                                                        directory.resolve(
                                                                "task" + index + "-cert.pub")));
                                assertThat(certificate.validAt(CLOCK.instant())).isTrue();
                                assertThat(KeyRelease.of(certificate)).contains(release);
                                final HostCertificate fields =
                                        new HostCertificate(
                                                HostCertificate.KIND + " user certificate",
                                                certificate.fingerprint(),
                                                PersonCard.fingerprint(certificate.signer()),
                                                certificate.keyId(),
                                                certificate.principals(),
                                                certificate.validAfter(),
                                                certificate.validBefore());
                                tasks[index] = task;
                                fingerprints[index] = certificate.fingerprint();
                                entries[index] =
                                        HostJson.write(
                                                fields.entry(login, task, certificate.line()));
                                certifier[0] = PersonCard.fingerprint(certificate.signer());
                            } catch (Exception ex) {
                                throw new AssertionError(ex);
                            }
                        });
        for (int index = 0; index < count; index++) {
            f.tree.put(
                    "/var/lib/porelo-host/tasks/"
                            + login
                            + "/"
                            + project
                            + "/"
                            + tasks[index]
                            + ".json",
                    entries[index]);
        }
        final String signer = Files.readString(directory.resolve("certifier.pub")).strip();
        final StringBuilder signers = new StringBuilder();
        for (int index = 0; index < 20; index++) {
            signers.append("person:workshop:person")
                    .append(index)
                    .append(" namespaces=\"git\" ")
                    .append(SigningKey.generate("").authorizedKeysLine())
                    .append('\n');
        }
        final StringBuilder certifiers = new StringBuilder();
        certifiers
                .append("task:")
                .append(project)
                .append(":* cert-authority,namespaces=\"git\" ")
                .append(signer)
                .append('\n');
        for (int index = 0; index < 4; index++) {
            certifiers
                    .append("task:")
                    .append(project)
                    .append(":* cert-authority,namespaces=\"git\" ")
                    .append(SigningKey.generate("").authorizedKeysLine())
                    .append('\n');
        }
        final Path revoked = directory.resolve("revoked.pub");
        final StringBuilder revokedKeys = new StringBuilder();
        for (int index = 0; index < 5; index++) {
            revokedKeys.append(SigningKey.generate("").authorizedKeysLine()).append('\n');
        }
        Files.writeString(revoked, revokedKeys);
        final Path krl = directory.resolve("revoked.krl");
        sshKeygen("-q", "-k", "-f", krl.toString(), revoked.toString());
        Files.write(f.tree.path("/etc/ssh/porelo-revoked.krl"), Files.readAllBytes(krl));
        f.tree.put("/etc/porelo-host/signers/" + project + ".allowed", signers.toString());
        f.tree.put("/etc/porelo-host/signers/" + project + ".certifiers", certifiers.toString());
        f.tree.put(
                "/etc/porelo-host/projects/" + project + ".conf",
                "admin="
                        + login
                        + "\nsigned_by="
                        + HostReadFixture.KEY
                        + "\npublisher=porelo-publisher-"
                        + project
                        + "\n");
        f.tree.person(login, "member=" + project + " developer\n", "");
        f.members.put(login, 1001L);
        final var applied =
                HostJson.object(
                        HostJson.parse(
                                f.tree.files()
                                        .read(
                                                f.tree.path(
                                                        "/etc/porelo-host/organization/applied.json"))));
        final var people = new ArrayList<Object>(HostJson.array(applied.get("persons")));
        people.add(HostJson.fields("login", login, "revoked", false, "expires", null));
        applied.put("persons", people);
        final var projects = new ArrayList<Object>(HostJson.array(applied.get("projects")));
        projects.add(
                HostJson.fields(
                        "project",
                        project,
                        "members",
                        List.of(HostJson.fields("login", login, "locked", false))));
        applied.put("projects", projects);
        f.tree.put("/etc/porelo-host/organization/applied.json", HostJson.write(applied));
        Files.createDirectories(
                f.tree.path(
                        f.home
                                + "/.local/share/containers/storage/volumes/forgejo-data/_data/"
                                + repository.substring("/var/lib/gitea/".length())
                                + "/objects/tmp_objdir-incoming-AbC123"));

        final List<List<String>> staged = new ArrayList<>();
        f.inspect =
                () -> {
                    long total = 0;
                    int credentials = 0;
                    for (final String argument : f.calls.getLast()) {
                        if (!argument.startsWith("LoadCredential=")) continue;
                        final String[] parts =
                                argument.substring("LoadCredential=".length()).split(":", 2);
                        final Path path = Path.of(parts[1]);
                        try {
                            total += Files.size(path);
                            credentials++;
                            if (parts[0].equals("certificates"))
                                staged.add(Files.readAllLines(path));
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                    assertThat(credentials).isEqualTo(4);
                    assertThat(total)
                            .as("all of the unit's credentials share one MiB")
                            .isLessThanOrEqualTo(PushRequest.MAXIMUM);
                };
        assertThat(f.push.certificates(project).lines())
                .as("every certificate is valid at the arrival")
                .hasSize(count);
        assertThat(f.push.certificates(project).getBytes(StandardCharsets.UTF_8).length)
                .as("the project's records are more than one credential holds")
                .isGreaterThan(PushRequest.MAXIMUM);
        final byte[] push =
                request(
                        BODY.replace(REPOSITORY, repository)
                                .replace("pusher alice", "pusher " + login));
        final Path ledger =
                f.tree.path(
                        "/var/lib/porelo-host/arrivals/"
                                + project
                                + "/"
                                + "r".repeat(100)
                                + ".jsonl");

        f.verifier =
                argv ->
                        verdicts(
                                List.of(
                                        taskRow(
                                                fingerprints[0],
                                                "task:" + project + ":" + tasks[0],
                                                "certificate",
                                                certifier[0])));
        assertThat(f.serve(push, f.uid)).as(f.errors::toString).startsWith("HTTP/1.1 200 OK");
        assertThat(f.calls).as("commits that carry their certificates are checked once").hasSize(1);
        assertThat(staged).as("and the check is handed no record").containsExactly(List.of());

        final int plain = 1234;
        f.calls.clear();
        staged.clear();
        f.verifier =
                argv ->
                        staged.getLast().stream()
                                        .anyMatch(
                                                line ->
                                                        fingerprints[plain].equals(
                                                                HostJson.object(
                                                                                HostJson.parse(
                                                                                        line))
                                                                        .get("fingerprint")))
                                ? verdicts(
                                        List.of(
                                                taskRow(
                                                        fingerprints[plain],
                                                        "task:" + project + ":" + tasks[plain],
                                                        "recorded",
                                                        certifier[0])))
                                : verdicts(List.of(unknownKey(NEXT, fingerprints[plain])));
        assertThat(f.serve(push, f.uid)).as(f.errors::toString).startsWith("HTTP/1.1 200 OK");
        assertThat(f.calls).as("a commit by a task's plain key brings a second check").hasSize(2);
        assertThat(staged.getFirst()).as("the first check is handed no record").isEmpty();
        assertThat(staged.getLast())
                .as("the second check is handed the plain key's record alone")
                .containsExactly(
                        ProjectRecords.pythonJson(
                                HostJson.object(HostJson.parse(entries[plain])), true));
        assertThat(unit(f.calls.getLast()))
                .as("each check runs in a unit of its own")
                .isNotEqualTo(unit(f.calls.getFirst()));
        assertThat(runtimeMax(f.calls.getFirst())).isEqualTo(Duration.ofSeconds(270));
        assertThat(runtimeMax(f.calls.getLast()))
                .as("the second check's unit gets only what the first one left of the one limit")
                .isPositive()
                .isLessThan(Duration.ofSeconds(270));
        assertThat(Files.readAllLines(ledger))
                .as("the accepted push is recorded once, from its final check")
                .hasSize(2);
        assertThat(
                        HostJson.object(
                                HostJson.object(
                                                HostJson.parse(
                                                        Files.readAllLines(ledger).getLast()))
                                        .get("signer")))
                .containsEntry("certificate", "recorded")
                .containsEntry("fingerprint", fingerprints[plain]);

        f.calls.clear();
        staged.clear();
        final List<Object> everyKey = new ArrayList<>();
        for (int index = 0; index < count; index++)
            everyKey.add(unknownKey("%040x".formatted(index + 1), fingerprints[index]));
        f.verifier = argv -> verdicts(everyKey);
        assertThat(f.serve(push, f.uid))
                .as("a push that itself needs more records than a credential holds is refused")
                .startsWith("HTTP/1.1 500")
                .endsWith(
                        "porelo: this push holds commits of too many tasks signed without their certificate\n");
        assertThat(f.calls).as("its second check never runs").hasSize(1);
        assertThat(Files.readAllLines(ledger)).as("and it records nothing").hasSize(2);
    }

    /** Puts a task record of alice's, valid at the arrival unless changed, and answers its line. */
    private static String record(Fixture f, String task, String fingerprint, String... changes)
            throws IOException {
        final var entry =
                HostJson.object(HostJson.parse(HostReadFixture.task("alice", task, fingerprint)));
        entry.put("valid_after", "2026-10-30T11:00:00Z");
        entry.put("valid_before", "2026-10-31T12:00:00Z");
        for (int index = 0; index < changes.length; index += 2)
            entry.put(
                    changes[index],
                    changes[index].equals("principals")
                            ? List.of(changes[index + 1])
                            : changes[index + 1]);
        final String project =
                HostJson.string(HostJson.array(entry.get("principals")).getFirst()).split(":")[1];
        f.tree.put(
                "/var/lib/porelo-host/tasks/alice/" + project + "/" + task + ".json",
                HostJson.write(entry));
        return ProjectRecords.pythonJson(entry, true);
    }

    /** Collects the certificates credential each check is handed. */
    private static List<List<String>> stagedCertificates(Fixture f) {
        final List<List<String>> staged = new ArrayList<>();
        f.inspect =
                () -> {
                    for (final String argument : f.calls.getLast())
                        if (argument.startsWith("LoadCredential=certificates:"))
                            try {
                                staged.add(
                                        Files.readAllLines(
                                                Path.of(
                                                        argument.substring(
                                                                "LoadCredential=certificates:"
                                                                        .length()))));
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                };
        return staged;
    }

    private static final String OTHER = "c".repeat(40);

    private static final String REVOKED =
            "signed by the task key "
                    + HostReadFixture.FINGERPRINT
                    + ", whose recorded certificate is not accepted: its certificate, its key or"
                    + " its certifier's key is revoked by the KRL";

    /**
     * The second check's answer is final: what it accepts is recorded alone, without the first
     * check's accepted rows; what it refuses or fails to judge records nothing. It is handed only
     * the records of the refused key, so another task's malformed record no longer stops the push,
     * while one among the records it is handed still fails it closed.
     */
    @ParameterizedTest
    @ValueSource(strings = {"accepted", "refused", "malformed"})
    void theSecondChecksAnswerIsFinal(String second) throws Exception {
        final var f = new Fixture();
        final String needed = record(f, "needed", HostReadFixture.FINGERPRINT);
        record(f, "broken", "SHA256:" + "M".repeat(43), "certificate", "no certificate");
        if (second.equals("malformed"))
            record(f, "also-needed", HostReadFixture.FINGERPRINT, "certificate", "no certificate");
        final var staged = stagedCertificates(f);
        final var recorded = new java.util.LinkedHashMap<String, Object>(commit());
        recorded.put("commit", OTHER);
        recorded.put(
                "signer",
                HostJson.fields(
                        "kind",
                        "task",
                        "fingerprint",
                        HostReadFixture.FINGERPRINT,
                        "principal",
                        "task:alpha:needed",
                        "certificate",
                        "recorded",
                        "signed_by",
                        "SHA256:" + "B".repeat(43)));
        final var refused = new java.util.LinkedHashMap<String, Object>(recorded);
        refused.put("verdict", "refused");
        refused.put("signer", null);
        refused.put("reason", REVOKED);
        f.verifier =
                argv ->
                        f.calls.size() == 1
                                ? verdicts(
                                        List.of(
                                                commit(),
                                                unknownKey(OTHER, HostReadFixture.FINGERPRINT)))
                                : switch (second) {
                                    case "accepted" -> verdicts(List.of(commit(), recorded));
                                    case "refused" -> verdicts(List.of(commit(), refused));
                                    default ->
                                            new HostPrograms.Result(
                                                    66,
                                                    "",
                                                    "porelo: /run/credentials/certificates:2: no certificate\n");
                                };

        final String answer = f.serve(request(BODY), f.uid);

        assertThat(f.calls)
                .as("a refused key with a valid record brings a second check")
                .hasSize(2);
        assertThat(staged.getFirst()).as("the first check is handed no record").isEmpty();
        assertThat(staged.getLast())
                .as("the second check is handed every valid record of the refused key, no other")
                .hasSize(second.equals("malformed") ? 2 : 1)
                .contains(needed);
        switch (second) {
            case "accepted" -> {
                assertThat(answer)
                        .startsWith("HTTP/1.1 200 OK")
                        .endsWith("porelo: 2 new commit(s) judged and recorded\n");
                assertThat(Files.readAllLines(f.ledger()))
                        .as("only the final check's rows are recorded")
                        .hasSize(2);
            }
            case "refused" -> {
                assertThat(answer)
                        .startsWith("HTTP/1.1 403 Forbidden")
                        .endsWith("porelo: " + OTHER + " " + REVOKED + "\n");
                assertThat(f.ledger()).as("a refused push records no arrival").doesNotExist();
            }
            default -> {
                assertThat(answer)
                        .as("a malformed record it is handed fails the push closed")
                        .startsWith("HTTP/1.1 500");
                assertThat(f.ledger()).doesNotExist();
            }
        }
    }

    /**
     * Only a clean refusal that names a key of a valid record of this project brings a second
     * check: a key whose record has ended or belongs to another project, or a check that crashed,
     * keeps the first answer.
     */
    @ParameterizedTest
    @ValueSource(strings = {"ended", "foreign", "none", "crash"})
    void aRefusalWithoutAValidRecordOfItsKeyIsTheAnswer(String kind) throws Exception {
        final var f = new Fixture();
        switch (kind) {
            case "ended" ->
                    record(
                            f,
                            "ended",
                            HostReadFixture.FINGERPRINT,
                            "valid_before",
                            "2026-10-30T12:00:00Z");
            case "foreign" ->
                    record(
                            f,
                            "foreign",
                            HostReadFixture.FINGERPRINT,
                            "principals",
                            "task:beta:foreign");
            case "crash" -> record(f, "needed", HostReadFixture.FINGERPRINT);
            default -> record(f, "other", "SHA256:" + "M".repeat(43));
        }
        final var refusal = verdicts(List.of(unknownKey(NEXT, HostReadFixture.FINGERPRINT)));
        f.answer =
                kind.equals("crash")
                        ? new HostPrograms.Result(69, refusal.output(), refusal.error())
                        : refusal;

        final String answer = f.serve(request(BODY), f.uid);

        assertThat(f.calls).as("no second check").hasSize(1);
        if (kind.equals("crash"))
            assertThat(answer).as("a crash stays a failure").startsWith("HTTP/1.1 500");
        else
            assertThat(answer)
                    .as("the first check's words are the answer")
                    .startsWith("HTTP/1.1 403 Forbidden")
                    .endsWith(
                            "porelo: "
                                    + NEXT
                                    + " signed by "
                                    + HostReadFixture.FINGERPRINT
                                    + ", which is no signer in force and no task key with a recorded certificate\n");
        assertThat(f.ledger()).doesNotExist();
    }

    /**
     * A first check that spends the unit's or the whole limit leaves no time for a second one: it
     * never runs, since RuntimeMaxSec=0 would be no limit at all.
     */
    @ParameterizedTest
    @ValueSource(longs = {270, 280})
    void aFirstCheckThatSpendsTheLimitLeavesNoSecondCheck(long seconds) throws Exception {
        final var f = new Fixture();
        record(f, "needed", HostReadFixture.FINGERPRINT);
        f.answer = verdicts(List.of(unknownKey(NEXT, HostReadFixture.FINGERPRINT)));
        final long[] readings = {0};
        f.push.nanos =
                () -> {
                    final long now = readings[0];
                    readings[0] = TimeUnit.SECONDS.toNanos(seconds);
                    return now;
                };

        final String answer = f.serve(request(BODY), f.uid);

        assertThat(f.calls).as("no second check").hasSize(1);
        assertThat(answer)
                .startsWith("HTTP/1.1 500")
                .endsWith("porelo: porelo commit verify could not run\n");
        assertThat(f.ledger()).doesNotExist();
    }

    /** An accepted verdict by a task's key, through its certificate or its record. */
    private static java.util.Map<String, Object> taskRow(
            String fingerprint, String principal, String how, String signedBy) {
        final var row = new java.util.LinkedHashMap<String, Object>();
        row.put("commit", NEXT);
        row.put("ref", "refs/heads/main");
        row.put("verdict", "accepted");
        row.put(
                "signer",
                HostJson.fields(
                        "kind",
                        "task",
                        "fingerprint",
                        fingerprint,
                        "principal",
                        principal,
                        "certificate",
                        how,
                        "signed_by",
                        signedBy));
        row.put("reason", "");
        return row;
    }

    /** A refused verdict by a key that is no signer in force and has no record, naming it. */
    private static java.util.Map<String, Object> unknownKey(String commit, String fingerprint) {
        final var row = new java.util.LinkedHashMap<String, Object>();
        row.put("commit", commit);
        row.put("ref", "refs/heads/main");
        row.put("verdict", "refused");
        row.put("signer", null);
        row.put(
                "reason",
                "signed by "
                        + fingerprint
                        + ", which is no signer in force and no task key with a recorded certificate");
        row.put("key", fingerprint);
        return row;
    }

    /** What porelo commit verify answers for these verdicts: 0 when all hold, 65 otherwise. */
    private static HostPrograms.Result verdicts(List<?> rows) {
        boolean accepted = true;
        final StringBuilder errors = new StringBuilder();
        for (final Object each : rows) {
            final var row = HostJson.object(each);
            if (!"accepted".equals(row.get("verdict"))) {
                accepted = false;
                errors.append(row.get("commit")).append(' ').append(row.get("reason")).append('\n');
            }
        }
        final String output =
                HostJson.write(
                        HostJson.fields(
                                "accepted",
                                accepted,
                                "checked_at",
                                "2026-10-30T12:00:00Z",
                                "commits",
                                rows));
        return new HostPrograms.Result(accepted ? 0 : 65, output, errors.toString());
    }

    private static String unit(List<String> argv) {
        return argv.stream().filter(each -> each.startsWith("--unit=")).findFirst().orElseThrow();
    }

    private static Duration runtimeMax(List<String> argv) {
        final String value =
                argv.stream()
                        .filter(each -> each.startsWith("RuntimeMaxSec="))
                        .findFirst()
                        .orElseThrow()
                        .substring("RuntimeMaxSec=".length());
        return value.endsWith("ms")
                ? Duration.ofMillis(Long.parseLong(value.substring(0, value.length() - 2)))
                : Duration.ofSeconds(Long.parseLong(value));
    }

    private static void sshKeygen(final String... arguments) throws Exception {
        final List<String> command = new ArrayList<>(List.of("ssh-keygen"));
        command.addAll(List.of(arguments));
        final Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).as("ssh-keygen finishes").isTrue();
            assertThat(process.exitValue()).as("ssh-keygen succeeds").isZero();
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void anEndedTasksCertificateStillJudgesItsSignedCommitsButItsTaskAdmitsNoPusher()
            throws Exception {
        final var f = new Fixture();
        final var ended =
                HostJson.object(
                        HostJson.parse(
                                HostReadFixture.task(
                                        "alice", "gone", HostReadFixture.FINGERPRINT)));
        ended.put("valid_after", "2026-10-30T12:00:00Z");
        ended.put("valid_before", "2026-10-31T12:00:00Z");
        ended.put("ended", true);
        f.tree.put(
                "/var/lib/porelo-host/tasks/alice/alpha/ended/"
                        + HostTasks.endedName(HostReadFixture.FINGERPRINT),
                HostJson.write(ended));
        assertThat(f.push.certificates("alpha"))
                .as("the certificate holds until its own end, ended task or not")
                .isEqualTo(ProjectRecords.pythonJson(ended, true) + "\n");
        assertThat(new HostTasks(f.tree.files()).read("alice")).isEmpty();
    }

    @Test
    void anOversizedRevocationListRefusesBeforeTheWorkerAndRemovesThePushDirectory()
            throws Exception {
        final var f = new Fixture();
        f.tree.put("/etc/ssh/porelo-revoked.krl", "a".repeat(PushRequest.MAXIMUM + 1));
        assertThat(f.serve(request(BODY), f.uid))
                .as("an unstageable revocation list cannot be omitted")
                .startsWith("HTTP/1.1 500 Internal Server Error")
                .endsWith(" is larger than a unit's credential\n");
        assertThat(f.calls).as("no worker can judge with a truncated KRL").isEmpty();
        try (var paths = Files.list(f.tree.path("/run/porelo-host/push"))) {
            assertThat(paths.toList())
                    .as("failed staging cannot leave per-push trust files")
                    .isEmpty();
        }
    }

    // Prevent account-wide task names from authorizing another project's branch.
    @Test
    void aPersonsTaskInAnotherProjectCannotAuthorizeThisProjectsRef() throws Exception {
        final var f = new Fixture();
        f.tree.person("alice", "member=alpha project-admin\nmember=beta project-admin\n", "");
        final var task =
                HostJson.object(
                        HostJson.parse(
                                HostReadFixture.task(
                                        "alice", "foreign", HostReadFixture.FINGERPRINT)));
        task.put("principals", List.of("task:beta:foreign"));
        f.tree.put("/var/lib/porelo-host/tasks/alice/foreign.json", HostJson.write(task));
        assertThat(
                        f.serve(
                                request(
                                        FIELDS.replace("pusher alice", "pusher porelo-alice")
                                                + "\n\n"
                                                + line(OLD, ZERO, "refs/heads/porelo/foreign")),
                                f.uid))
                .as("a task's name authorizes only its recorded project")
                .startsWith("HTTP/1.1 403 Forbidden");
        assertThat(f.calls).as("a foreign task cannot reach verification").isEmpty();
    }

    @Test
    void anEndedTaskRecordStillOwnsItsProjectsBranch() throws Exception {
        final var f = new Fixture();
        f.tree.person("alice", "member=alpha project-admin\n", "");
        final var task =
                HostJson.object(
                        HostJson.parse(
                                HostReadFixture.task(
                                        "alice", "ended", HostReadFixture.FINGERPRINT)));
        task.put("valid_before", "2026-10-01T00:00:00Z");
        f.tree.put("/var/lib/porelo-host/tasks/alice/ended.json", HostJson.write(task));
        assertThat(
                        f.serve(
                                request(
                                        FIELDS.replace("pusher alice", "pusher porelo-alice")
                                                + "\n\n"
                                                + line(OLD, ZERO, "refs/heads/porelo/ended")),
                                f.uid))
                .as("task end removes the token, while the retained record still names the branch")
                .startsWith("HTTP/1.1 200 OK");
    }

    // A task that goes on in an earlier one's branch pushes that one, and no other.
    @Test
    void aTaskThatGoesOnInABranchPushesThatOneAlone() throws Exception {
        final var f = new Fixture();
        f.tree.person("alice", "member=alpha project-admin\n", "");
        final var task =
                HostJson.object(
                        HostJson.parse(
                                HostReadFixture.task(
                                        "alice", "next", HostReadFixture.FINGERPRINT)));
        task.put("goes_on_in", "porelo/earlier");
        final Path record =
                f.tree.put(
                        "/var/lib/porelo-host/tasks/alice/alpha/next.json", HostJson.write(task));
        assertThat(deletion(f, "porelo/earlier")).startsWith("HTTP/1.1 200 OK");
        assertThat(deletion(f, "porelo/next")).startsWith("HTTP/1.1 403 Forbidden");
        assertThat(deletion(f, "main")).startsWith("HTTP/1.1 403 Forbidden");

        Files.delete(record);
        task.put("ended", true);
        f.tree.put(
                "/var/lib/porelo-host/tasks/alice/alpha/ended/"
                        + HostTasks.endedName(HostReadFixture.FINGERPRINT),
                HostJson.write(task));
        assertThat(deletion(f, "porelo/earlier"))
                .as("the right ends with the task")
                .startsWith("HTTP/1.1 403 Forbidden");
    }

    /** Alice's task account deletes a branch, which needs its right to it and no verifier. */
    private static String deletion(Fixture f, String branch) throws Exception {
        return f.serve(
                request(
                        FIELDS.replace("pusher alice", "pusher porelo-alice")
                                + "\n\n"
                                + line(OLD, ZERO, "refs/heads/" + branch)),
                f.uid);
    }

    // A crashed first append cannot turn unknown pre-hook history into an empty answer.
    @Test
    void followDoesNotPublishAnEmptyPrivateLedger() throws Exception {
        final var f = new Fixture();
        f.tree.put("/var/lib/porelo-host/arrivals/alpha/app.jsonl", "");
        f.publications.prepare(List.of("alpha"));
        assertThat(f.tree.path("/etc/porelo-host/organization/arrivals/alpha/app.jsonl"))
                .doesNotExist();
    }

    // Prevent lock and disk failures from being blamed on the hook's HTTP input.
    @Test
    void aConfigurationLockFailureIsAHostFailureWithAJournalDiagnostic() throws Exception {
        final var f = new Fixture();
        final Path conf = f.tree.path("/etc/porelo-host/forge.conf");
        final var once = new java.util.concurrent.atomic.AtomicBoolean();
        f.tree.afterAttributes =
                path -> {
                    if (path.equals(conf) && once.compareAndSet(false, true)) {
                        try {
                            Files.delete(conf);
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                };
        assertThat(f.serve(request(BODY), f.uid))
                .as("a configuration lock failure is not a request-read failure")
                .startsWith("HTTP/1.1 500 Internal Server Error")
                .contains("the host could not judge or record this push");
        assertThat(f.errors.toString())
                .as("every served 500 reaches the journal")
                .contains("could not judge or record");
    }

    @ParameterizedTest
    @ValueSource(strings = {"worker", "dependency", "input"})
    void everyServerFailureHasAStandardErrorDiagnostic(String failure) throws Exception {
        final var f = new Fixture();
        final var out = new ByteArrayOutputStream();
        if (failure.equals("worker")) f.answer = new HostPrograms.Result(0, "not JSON");
        if (failure.equals("dependency")) f.absent = "porelo";
        final java.io.InputStream input =
                failure.equals("input")
                        ? new java.io.InputStream() {
                            @Override
                            public int read() throws IOException {
                                throw new IOException("fixture read failure");
                            }
                        }
                        : new ByteArrayInputStream(request(BODY));
        f.push.serve(input, out, f.uid);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("the host fails closed")
                .startsWith("HTTP/1.1 500 Internal Server Error");
        assertThat(f.errors.toString())
                .as("every 500 must explain the failure on stderr: " + failure)
                .isNotBlank();
        if (failure.equals("input"))
            assertThat(out.toString(StandardCharsets.UTF_8))
                    .as("only request-read failures blame the request")
                    .contains("the hook's request could not be read");
    }
}
