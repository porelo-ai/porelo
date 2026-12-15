package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.VaultShare;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.VaultNames;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.testsupport.TransportLogin;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for the machines a machine admits: only the machine let in is named, an offline project
 * admits nobody, and a secret never lands where a person or a log can read it.
 */
@org.junit.jupiter.api.extension.ExtendWith(TransportLogin.class)
class MachineTransportsTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    /** A secret long enough to be withheld, and recognizable wherever it leaks. */
    private static final String TOKEN = "machine-token-SECRET-1234";

    /** The vault most tests open, sealed once with the production cost; each test copies it. */
    private static Path sealedVault;

    @BeforeAll
    static void sealVault(@TempDir final Path shared) {
        sealedVault = shared.resolve("vault");
        new org.fuin.porelo.vault.VaultFile(sealedVault).write(entries(Map.of()), PASSPHRASE);
    }

    private static Map<String, VaultEntry> entries(final Map<String, String> project) {
        final Map<String, VaultEntry> entries = new LinkedHashMap<>();
        entries.put(
                VaultNames.TRANSPORT_PREFIX + "room/account", VaultEntry.of("{\"ADMIN\":\"a-1\"}"));
        if (!project.isEmpty()) {
            entries.put(
                    VaultNames.TRANSPORT_PREFIX + "room/project/p",
                    VaultEntry.of(org.fuin.porelo.wire.Json.write(project)));
        }
        return entries;
    }

    @TempDir Path dir;

    private final FakeCommandRunner runner = new TransportTestRunner();

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private @Nullable PoreloContext used;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        try {
            LegacyTaskFixture.record(context, "porelo-p-review", "p", "a".repeat(64));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        used = context;
        return context;
    }

    @AfterEach
    void forgetWhatTheKeyringHolds() {
        if (used != null && KernelKeyring.available()) {
            new KernelKeyring(used.paths().vault().vaultKeyringKey()).forget();
            VaultShare.forget(used.paths());
        }
    }

    /**
     * A vault holding the transport's account, opened by a passphrase asked for rather than the
     * kernel keyring, so these tests run where the keyring is refused too, a task among them.
     */
    private PoreloContext unlockedVault() throws IOException {
        return unlockedVault(Map.of());
    }

    /** A vault as {@link #unlockedVault()}, holding the project's secrets {@code project} too. */
    private PoreloContext unlockedVault(final Map<String, String> project) throws IOException {
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        used = context;
        Files.createDirectories(context.vault().path().getParent());
        if (project.isEmpty()) {
            Files.copy(sealedVault, context.vault().path());
        } else {
            context.vault().write(entries(project), PASSPHRASE);
        }
        assertThat(context.openerAsking(false, new PrintWriter(new StringWriter())))
                .as("the vault opens for the test")
                .isPresent();
        return context;
    }

    /** A project registered here whose conversation is on the transport {@code room}. */
    private Project project(final PoreloContext context, final String securityClass)
            throws IOException {
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        final Path file = dir.resolve("p-project.yml");
        Files.writeString(
                file,
                "project:\n  name: \"p\"\n  security_class: \""
                        + securityClass
                        + "\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "mail:\n  transports:\n    room:\n      homeserver: \"https://project.example\"\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve("p"),
                file + "\n",
                StandardCharsets.UTF_8);
        return GateSupport.byName(context, "p");
    }

    /** The transport {@code room}, which lets other machines in. */
    private void transport() throws IOException {
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"lifecycle\":[\"setup\",\"settings\",\"admit\",\"dismiss\","
                        + "\"clear\"],\"takes\":[\"login\"]}");
        runner.answering(" settings", "{\"refused\":[],\"warnings\":[]}");
    }

    private static final org.fuin.porelo.vault.SigningKey ALICE =
            org.fuin.porelo.vault.SigningKey.generate("alice");
    private static final org.fuin.porelo.vault.SigningKey BOB =
            org.fuin.porelo.vault.SigningKey.generate("bob");

    /** Who the project has: a row each. */
    private static OrganizationProjects.Key row(
            final String login, final org.fuin.porelo.vault.SigningKey key) {
        return PlacedFixture.key(login, org.fuin.porelo.vault.PersonCard.keyLine(key));
    }

    /** An organization's project with both persons, as its last start placed it. */
    private Project followed(final PoreloContext context) throws IOException {
        PlacedFixture.place(
                context,
                "p",
                "project:\n  name: \"p\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "mail:\n  transports:\n    room: {homeserver: \"https://access.example\"}\n"
                        + "  peers:\n    people: {address: \"room:\", trust: \"external\"}\n",
                row("bob", BOB),
                row("alice", ALICE));
        return GateSupport.byName(context, "p");
    }

    /** The project as placed anew with bob having no row: locked, revoked or never listed. */
    private void withoutBob(final PoreloContext context) throws IOException {
        PlacedFixture.record(context, "p", row("alice", ALICE));
    }

    // Harm guarded: join and reset must not create credentials for a person the project denies.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aDeniedJoinRefusesBeforeAnyTransportCall(final boolean reset) throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        followed(context);
        withoutBob(context);
        runner.answering(" join", "{\"shown\":\"" + TOKEN + "\"}");
        final int before = runner.invocations().size();
        final List<String> args = new java.util.ArrayList<>(List.of("talk", "join", "p", "bob"));
        if (reset) {
            args.add("--reset");
        }

        assertThat(execute(context, args.toArray(String[]::new)))
                .as("a denied login cannot create or reset an account: " + err)
                .isEqualTo(69);
        assertThat(err.toString())
                .as("the login and refusal are named")
                .contains("bob", "not admitted");
        assertThat(out.toString() + err).as("no credential is printed").doesNotContain(TOKEN);
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("even describe and setup must wait until admission")
                .noneMatch(
                        command ->
                                command.arguments().stream()
                                        .anyMatch(argument -> argument.endsWith("/adapter")));
    }

    // Harm guarded: a later verb's words reported under a start that has moved on.
    @Test
    void aStartsStepHearsNothingOfWhatComesAfterItsConversation() throws Exception {
        final PoreloContext context = unlockedVault();
        transport();
        final Project project = project(context, "guarded");
        runner.answering(
                " setup",
                "{\"conversation\":\"!r\",\"room\":\"#p:access.example\",\"login\":\"made-here\",\"admitted\":true}");
        runner.answering(
                " enroll", "{\"secrets\":{\"TASK_TOKEN\":\"kept-for-the-task\"}}", "enrolling\n");
        runner.answering(" retire", "{}", "retiring\n");
        final List<StartStep> steps = new java.util.ArrayList<>();
        final TaskConversations conversations = new TaskConversations(context);

        conversations.enroll(project, "t1", null, new StartSteps(steps::add));
        conversations.retire(project, "t1", new PrintWriter(new StringWriter()));

        assertThat(runner.lines()).as("it did run").anyMatch(line -> line.contains(" retire"));
        assertThat(steps)
                .extracting(StartStep::waitingOn)
                .noneMatch(said -> said.contains("retiring"));
    }

    // Harm guarded: the streamed path showing what only the failure path redacts today.
    @Test
    void whatATransportSaysWhileItWaitsIsShownWithoutTheSecretsHandedIn() throws Exception {
        final PoreloContext context =
                unlockedVault(
                        Map.of(
                                "ROOM_TOKEN",
                                TOKEN,
                                "ROOM_KEY",
                                "one-line-of-a-key\nshort7x\n  spaced7  "));
        transport();
        project(context, "guarded");
        runner.answering(
                " setup",
                "{\"conversation\":\"!r\",\"room\":\"#p:access.example\",\"login\":\"made-here\",\"admitted\":true}",
                "waiting on the homeserver\n"
                        + "using \u001b[31m"
                        + TOKEN
                        + "\u001b[0m\n\n"
                        + "line short7x and spaced7\n");
        final List<String> said = new java.util.ArrayList<>();
        final TransportLifecycle lifecycle =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));
        lifecycle.saying(said::add);

        lifecycle.setup("room", "p", Map.of("homeserver", "https://project.example"), false);

        assertThat(said)
                .containsExactly(
                        "room: waiting on the homeserver",
                        "room: using [withheld]",
                        "room: line [withheld] and [withheld]");
    }

    // Harm guarded: a saved join must not turn an admission refusal into an existing-account
    // answer.
    @Test
    void aSavedJoinCannotHideTheAdmissionRefusal() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Project project = followed(context);
        joined(context, Map.of("bob", "@bob:hs"));
        withoutBob(context);
        final int before = runner.invocations().size();

        assertThatThrownBy(() -> Conversations.join(context, project, "bob", false))
                .as("a denied login has no existing account to offer through the API")
                .isInstanceOfSatisfying(
                        Conversations.Refused.class,
                        refused -> {
                            assertThat(refused.getMessage())
                                    .as("the denial is named")
                                    .contains("bob", "not admitted");
                            assertThat(refused.code())
                                    .as("an admission refusal is unavailable")
                                    .isEqualTo(69);
                            assertThat(refused.exists())
                                    .as("the denied account is not offered")
                                    .isNull();
                        });
        assertThat(runner.invocations().subList(before, runner.invocations().size()))
                .as("a saved join cannot trigger transport calls")
                .noneMatch(
                        command ->
                                command.arguments().stream()
                                        .anyMatch(argument -> argument.endsWith("/adapter")));
    }

    // Harm guarded: read-receipt polling must not contact a denied person's account.
    @Test
    void readReceiptsAreAskedOnlyOfAdmittedPersons() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"confirms\":\"read\",\"persons\":true,"
                        + "\"lifecycle\":[\"members\"]}");
        runner.answering(" receipt ", "{\"state\":\"pending\"}");
        withoutBob(context);
        joined(context, Map.of("bob", "@bob:hs", "charlie", "@charlie:hs"));
        final Path taken =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/taken"));
        Files.writeString(taken.resolve("p.json"), "{\"alice\":\"@alice:hs\"}");
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            entries.put(
                                    VaultNames.TRANSPORT_PREFIX + "room/task/porelo-p-review",
                                    VaultEntry.of("{\"TASK\":\"task-token\"}"));
                            return entries;
                        });
        Files.createDirectories(review.sent());
        for (final String login : List.of("alice", "bob", "charlie")) {
            Files.writeString(
                    review.sent().resolve(login + ".json"),
                    "{\"metadata\":{\"to\":\"" + login + "\"}}");
            Files.writeString(
                    review.sent().resolve(login + ".json.receipt.json"),
                    "{\"reference\":\"$" + login + "\"}");
        }

        conversations(context).confirm(group(review));

        assertThat(
                        runner.invocations().stream()
                                .filter(command -> command.arguments().contains("receipt"))
                                .map(command -> command.arguments().getLast())
                                .toList())
                .as("taken admitted persons count; locked and unnamed joins do not")
                .containsExactly("@alice:hs");
    }

    private static void joined(final PoreloContext context, final Map<String, String> people)
            throws IOException {
        final Path members =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/members"));
        Files.writeString(members.resolve("p.json"), org.fuin.porelo.wire.Json.write(people));
    }

    // Harm guarded: a project lock or revoked key must stop room invitations and incoming words.
    @Test
    void lockedAndRevokedPersonsAreNeitherInvitedNorHeard() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport(
                "{\"invited\":[],\"removed\":[],\"persons_invited\":[],\"persons_removed\":[]}");
        followed(context);
        PlacedFixture.record(context, "p");
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .persons("room", "p"))
                .as("neither is heard by account")
                .isEmpty();
    }

    /** The transport {@code room}, making rooms and keeping their members. */
    private void roomTransport() throws IOException {
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"lifecycle\":[\"setup\",\"settings\",\"members\"],"
                        + "\"takes\":[\"login\"]}");
        runner.answering(" settings", "{\"refused\":[],\"warnings\":[]}");
        runner.answering(
                " setup",
                "{\"conversation\":\"!r\",\"room\":\"#p:access.example\",\"login\":\"made-here\","
                        + "\"admitted\":true}");
        runner.answering(" members", "{\"invited\":[\"x\"],\"removed\":[]}");
    }

    /** The transport {@code room}, keeping persons in its rooms beside machines. */
    private void personsTransport(final String members) throws IOException {
        roomTransport();
        // As a transport describes itself now: people's words announced as a field of their own,
        // and the persons kept with members, which is always given them.
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,"
                        + "\"lifecycle\":[\"setup\",\"settings\",\"members\"],"
                        + "\"takes\":[\"login\"]}");
        runner.answering(" members", members);
    }

    /** What follows an option in the last {@code members} run, or {@code null} without it. */
    private @Nullable String membersOption(final String option) {
        final List<String> members =
                runner.invocations().stream()
                        .filter(each -> each.arguments().contains("members"))
                        .reduce((before, after) -> after)
                        .orElseThrow()
                        .arguments();
        final int at = members.indexOf(option);
        return at < 0 ? null : members.get(at + 1);
    }

    @Test
    void aPersonsWordsAreTakenWithoutAJoinAndTheyCanBeAnswered() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");

        final var outcome = conversations(context).pass(group(review));

        assertThat(outcome.failures()).noneMatch(each -> each.startsWith("dropped"));
        assertThat(fromIn(review)).as("handed to the task as bob's words").containsExactly("bob");
        assertThat(kept(context, "taken"))
                .as("kept apart from who joined, so a task can answer him")
                .isEqualTo(Map.of("bob", "@bob:hs"));
        assertThat(kept(context, "members")).as("nobody joined").isEmpty();
        assertThat(Conversations.members(context, GateSupport.byName(context, "p")))
                .as("a task answers him by name")
                .isEqualTo(Map.of("bob", "@bob:hs"));
    }

    @Test
    void aPersonTheAccessFileDropsIsForgotten() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");
        conversations(context).pass(group(review));
        withoutBob(context);

        assertThat(Conversations.members(context, GateSupport.byName(context, "p")))
                .as("no task answers him any more, before any pass")
                .isEmpty();
        said(context, "t2--room-person-two.json", "@bob:hs", null);
        final var outcome = conversations(context).pass(group(review));

        assertThat(fromIn(review)).as("only his words from before").containsExactly("bob");
        assertThat(outcome.failures())
                .anySatisfy(each -> assertThat(each).contains("t2--room-person-two.json"));
    }

    @Test
    void aSecondSenderClaimingTheSamePersonInOneBatchIsRefused() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");
        said(context, "t2--room-person-two.json", "@mallory:hs", "bob");

        final var outcome = conversations(context).pass(group(review));

        assertThat(fromIn(review)).containsExactly("bob");
        assertThat(outcome.failures()).anySatisfy(each -> assertThat(each).contains("@mallory:hs"));
        assertThat(kept(context, "taken")).isEqualTo(Map.of("bob", "@bob:hs"));
    }

    @Test
    void thisMachinesOwnAccountIsNeverTakenForAPerson() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context, "@made-here:hs");
        said(context, "t1--room-person-one.json", "@made-here:hs", "bob");

        final var outcome = conversations(context).pass(group(review));

        assertThat(fromIn(review)).isEmpty();
        assertThat(outcome.failures())
                .anySatisfy(each -> assertThat(each).contains("@made-here:hs"));
        assertThat(kept(context, "taken")).as("bob's own account is still free").isEmpty();
    }

    @Test
    void aTransportThatKeepsNoPersonsInTheRoomHasNoPersonTakenByAccount() throws Exception {
        // Without members nobody is let into the room by the access file, so only a join counts.
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,"
                        + "\"lifecycle\":[\"setup\",\"settings\"],"
                        + "\"takes\":[\"login\"]}");
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");

        conversations(context).pass(group(review));

        assertThat(fromIn(review)).isEmpty();
        assertThat(kept(context, "taken")).isEmpty();
    }

    @Test
    void aLockOrRevocationOverridesAManualJoin() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        Files.writeString(
                Files.createDirectories(
                                context.paths().xdg().state().resolve("transport/room/members"))
                        .resolve("p.json"),
                "{\"bob\":\"@bob:hs\"}");
        withoutBob(context);
        said(context, "t1--room-person-one.json", "@bob:hs", null);

        conversations(context).pass(group(review));

        assertThat(fromIn(review))
                .as("a manual join cannot bypass an explicit project denial")
                .isEmpty();
        assertThat(Conversations.members(context, GateSupport.byName(context, "p")))
                .as("denied persons cannot receive answers either")
                .isEmpty();
        assertThat(kept(context, "members"))
                .as("unlocking can admit the joined account again")
                .isEqualTo(Map.of("bob", "@bob:hs"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{", "{}"})
    void aDamagedFollowCannotReinstateAJoinedPerson(final String damaged) throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Project project = followed(context);
        Files.writeString(
                Files.createDirectories(
                                context.paths().xdg().state().resolve("transport/room/members"))
                        .resolve("p.json"),
                "{\"bob\":\"@bob:hs\"}");
        withoutBob(context);
        assertThat(Conversations.members(context, project))
                .as("the members locks bob out")
                .isEmpty();

        Files.writeString(
                context.paths().projects().organizationProjects().resolve("p.json"), damaged);

        assertThat(Conversations.members(context, project))
                .as(
                        "a damaged follow is not permission to answer a previously denied joined account")
                .isEmpty();
    }

    @Test
    void aJoinStaysRecordedButIsNotHeardWhenTheAccessFileDropsAPerson() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");
        conversations(context).pass(group(review));
        // As talk join keeps a person.
        Files.writeString(
                Files.createDirectories(
                                context.paths().xdg().state().resolve("transport/room/members"))
                        .resolve("p.json"),
                "{\"bob\":\"@bob:hs\"}");
        withoutBob(context);
        said(context, "t2--room-person-two.json", "@bob:hs", null);

        conversations(context).pass(group(review));

        assertThat(fromIn(review))
                .as("a join cannot readmit a dropped person")
                .containsExactly("bob");
        assertThat(kept(context, "members")).isEqualTo(Map.of("bob", "@bob:hs"));
    }

    @Test
    void aDamagedRecordOfWhoWasTakenLetsNobodyIn() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        final Path taken =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/taken"));
        Files.writeString(taken.resolve("p.json"), "{\"bob\":");
        said(context, "t1--room-person-one.json", "@bob:hs", null);

        conversations(context).pass(group(review));

        assertThat(fromIn(review)).isEmpty();
        assertThat(Conversations.members(context, GateSupport.byName(context, "p"))).isEmpty();
    }

    @Test
    void clearingTheConversationRemovesWhoWasTaken() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");
        conversations(context).pass(group(review));
        runner.answering(" clear", "{\"removed\":[]}");

        new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()))
                .clear("room", "p", Map.of());

        assertThat(context.paths().xdg().state().resolve("transport/room/taken/p.json"))
                .doesNotExist();
    }

    @Test
    void aPersonsWordsInADirectChatAreHeardUntilTheAccessFileDropsThem() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        final Mailbox review = conversation(context);
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,"
                        + "\"lifecycle\":[\"setup\",\"settings\",\"members\",\"enroll\"],"
                        + "\"takes\":[\"login\",\"persons\",\"direct\"]}");
        runner.answering(
                " enroll", "{\"secrets\":{\"T\":\"t-1\"},\"address\":\"@porelo-p-review:hs\"}");
        final TransportLifecycle lifecycle =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));
        lifecycle.enroll("room", "p", "porelo-p-review", Map.of());
        saidDirectly(context, "t1--room-person-one.json", "@bob:hs", "bob");

        conversations(context).pass(group(review));
        withoutBob(context);
        saidDirectly(context, "t2--room-person-two.json", "@bob:hs", null);
        final var outcome = conversations(context).waitDirect(group(review).getFirst());

        assertThat(fromIn(review)).as("only the words from before").containsExactly("bob");
        assertThat(outcome.failures())
                .anySatisfy(each -> assertThat(each).contains("t2--room-person-two.json"));
    }

    @Test
    void aMachineThatDidNotMakeTheRoomTakesAPersonToo() throws Exception {
        final PoreloContext context = unlockedVault();
        personsTransport("{\"invited\":[],\"removed\":[]}");
        runner.answering(
                " setup",
                "{\"conversation\":\"!r\",\"room\":\"#p:access.example\","
                        + "\"login\":\"follower\",\"admitted\":true,"
                        + "\"secrets\":{\"POLLER\":\"p-1\"}}");
        followed(context);
        new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()))
                .setup("room", "p", Map.of());
        final Mailbox review = new Mailbox(dir.resolve("review"));
        review.create();
        said(context, "t1--room-person-one.json", "@bob:hs", "bob");

        conversations(context).pass(group(review));

        assertThat(fromIn(review)).containsExactly("bob");
    }

    @Test
    void onTheHostsHomeserverAnAdmittedPersonIsTakenThoughTheTransportOffersNoMembers()
            throws Exception {
        // As the Chat transport describes itself since the host keeps the room's persons: their
        // words handed over, and no members verb (porelo-move-3, 2026-11-08).
        final PoreloContext context = unlockedVault();
        final Mailbox review = hostsRoom(context, null);
        saidIn(context, "chat", "t1--chat-person-one.json", "@bob:hs", "bob");
        saidIn(context, "chat", "t2--chat-person-two.json", "@eve:hs", "eve");

        final TransportConversations.Outcome outcome =
                conversations(context)
                        .pass(List.of(member("porelo-p-review", review, "p", "chat")));

        assertThat(fromIn(review)).as("bob is admitted, eve is not").containsExactly("bob");
        assertThat(outcome.failures())
                .anySatisfy(
                        each ->
                                assertThat(each)
                                        .contains("t2--chat-person-two.json")
                                        .contains("not in the project's conversation"));
    }

    @Test
    void onAHomeserverTheProjectNamesNoPersonIsTakenByAccountWithoutMembers() throws Exception {
        // There anybody with its registration token could make an account named bob.
        final PoreloContext context = unlockedVault();
        final Mailbox review = hostsRoom(context, "https://elsewhere.example");
        saidIn(context, "chat", "t1--chat-person-one.json", "@bob:hs", "bob");

        conversations(context).pass(List.of(member("porelo-p-review", review, "p", "chat")));

        assertThat(fromIn(review)).isEmpty();
    }

    @Test
    void aPlacedFileOnlyInTheAccountsOwnDirectoryTakesNoPerson() throws Exception {
        // Scenario: the host no longer lets this account read its file, as after a lock-out, or
        // never wrote one; the account's own record, which it may write itself, still names the
        // host's homeserver and bob's key. Neither makes bob's line be taken by its account.
        final PoreloContext context = unlockedVault();
        final Mailbox review = hostsRoom(context, null, "chat", false);
        saidIn(context, "chat", "t1--chat-person-one.json", "@bob:hs", "bob");

        final TransportConversations.Outcome outcome =
                conversations(context)
                        .pass(List.of(member("porelo-p-review", review, "p", "chat")));

        assertThat(fromIn(review)).as("only the host's file admits by account").isEmpty();
        assertThat(outcome.failures())
                .anySatisfy(
                        each ->
                                assertThat(each)
                                        .contains("t1--chat-person-one.json")
                                        .contains("not in the project's conversation"));
    }

    @Test
    void onATransportOtherThanChatTheHostsFileTakesNoPerson() throws Exception {
        // Scenario: the host placed the project with its homeserver, but the room is on another
        // transport that hands over persons' words without a members verb; the host keeps no room
        // there, so nobody is taken by their account.
        final PoreloContext context = unlockedVault();
        final Mailbox review = hostsRoom(context, null, "room", true);
        saidIn(context, "room", "t1--room-person-one.json", "@bob:hs", "bob");

        conversations(context).pass(List.of(member("porelo-p-review", review, "p", "room")));

        assertThat(fromIn(review)).isEmpty();
    }

    /**
     * A project placed by a host that runs its homeserver, with a chat transport that hands over
     * persons' words and offers no members verb; the project names a homeserver of its own when one
     * is given.
     */
    private Mailbox hostsRoom(final PoreloContext context, final @Nullable String own)
            throws Exception {
        return hostsRoom(context, own, "chat", true);
    }

    /**
     * A project placed as {@link #hostsRoom(PoreloContext, String)}, on the transport {@code
     * scheme}; the host's own file is written only where {@code hostWrote} says so, as for a person
     * the host locked out, while this account's own record keeps what the last start placed.
     */
    private Mailbox hostsRoom(
            final PoreloContext context,
            final @Nullable String own,
            final String scheme,
            final boolean hostWrote)
            throws Exception {
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, scheme);
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\""
                        + scheme
                        + "\",\"poll\":true,\"persons\":true,"
                        + "\"lifecycle\":[\"setup\",\"settings\"],\"takes\":[\"login\"]}");
        runner.answering(" settings", "{\"refused\":[],\"warnings\":[]}");
        runner.answering(
                " setup",
                "{\"conversation\":\"!r\",\"room\":\"#p:hs\",\"login\":\"follower\","
                        + "\"admitted\":true,\"secrets\":{\"POLLER\":\"p-1\"}}");
        final OrganizationProjects.Placed placed =
                new OrganizationProjects.Placed(
                        "p",
                        "c0",
                        "https://forge.example/p.git",
                        null,
                        List.of(row("bob", BOB), row("alice", ALICE)),
                        new OrganizationProjects.Transport(
                                "chat",
                                Map.of(
                                        "homeserver",
                                        "unix:/run/porelo-chat/client.sock",
                                        "room",
                                        "!r")),
                        null);
        OrganizationProjects.of(context).write(placed);
        if (hostWrote) {
            new OrganizationProjects(hostFiles(), hostFiles()).write(placed);
        }
        final Path clone = context.paths().projects().organizationClone("p");
        Directories.create(clone);
        Files.writeString(
                clone.resolve("project.yml"),
                "project:\n  name: \"p\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "mail:\n  transports:\n    "
                        + scheme
                        + ": {"
                        + (own == null ? "" : "homeserver: \"" + own + "\"")
                        + "}\n"
                        + "  peers:\n    people: {address: \""
                        + scheme
                        + ":\", trust: \"external\"}\n");
        new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()))
                .setup(scheme, "p", Map.of());
        final Mailbox review = new Mailbox(dir.resolve("review"));
        review.create();
        return review;
    }

    /** Where the host's files are in these tests, in place of the host's directory under /etc. */
    private Path hostFiles() throws IOException {
        return Files.createDirectories(dir.resolve("host-files"));
    }

    /** A person's words as a transport left them in a project's inbound. */
    private static void saidIn(
            final PoreloContext context,
            final String scheme,
            final String name,
            final String sender,
            final String account)
            throws IOException {
        final Path inbound =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .state()
                                .resolve("transport/" + scheme + "/inbound/p"));
        Files.writeString(
                inbound.resolve(name),
                "{\"sender\":\""
                        + sender
                        + "\",\"account\":\""
                        + account
                        + "\",\"body\":\"hi\",\"to\":[]}");
    }

    /** A person's words in a direct chat with the review task, as the transport left them. */
    private static void saidDirectly(
            final PoreloContext context,
            final String name,
            final String sender,
            final @Nullable String account)
            throws IOException {
        final Path into =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .state()
                                .resolve("transport/room/direct/porelo-p-review"));
        Files.writeString(
                into.resolve(name),
                "{\"sender\":\""
                        + sender
                        + "\""
                        + (account == null ? "" : ",\"account\":\"" + account + "\"")
                        + ",\"direct\":true,\"body\":\"hi\",\"to\":[\"@porelo-p-review:hs\"]}");
    }

    /** The project's room made here, and the one task that reads it. */
    private Mailbox conversation(final PoreloContext context) throws Exception {
        return conversation(context, "");
    }

    /** The project's room made here under this machine's account, and the task that reads it. */
    private Mailbox conversation(final PoreloContext context, final String address)
            throws Exception {
        runner.answering(
                " setup",
                "{\"conversation\":\"!r\",\"room\":\"#p:access.example\","
                        + "\"login\":\"made-here\",\"address\":\""
                        + address
                        + "\",\"admitted\":true,\"secrets\":{\"POLLER\":\"p-1\"}}");
        followed(context);
        new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()))
                .setup("room", "p", Map.of());
        // Made, as a started task's is: nothing a transport hands over makes a mailbox.
        final Mailbox review = new Mailbox(dir.resolve("review"));
        review.create();
        return review;
    }

    private static List<TransportConversations.Member> group(final Mailbox review) {
        return List.of(member("porelo-p-review", review, "p", "room"));
    }

    /** The conversations as a pass sees them, with the host's files of these tests. */
    private TransportConversations conversations(final PoreloContext context) {
        return new TransportConversations(
                TransportConversations.Parts.of(context)
                        .withFilesAndPrograms(
                                dir.resolve("host-files"),
                                TransportVerbs.programs(context.runner())),
                TransportDirectory.of(context.paths().messaging()));
    }

    /** A person's words as the transport left them, with the host account it names, if any. */
    private static void said(
            final PoreloContext context,
            final String name,
            final String sender,
            final @Nullable String account)
            throws IOException {
        final Path inbound =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/inbound/p"));
        Files.writeString(
                inbound.resolve(name),
                "{\"sender\":\""
                        + sender
                        + "\""
                        + (account == null ? "" : ",\"account\":\"" + account + "\"")
                        + ",\"body\":\"hi\",\"to\":[]}");
    }

    /** Whom each message the task was handed is from. */
    private static List<Object> fromIn(final Mailbox review) throws IOException {
        if (!Files.isDirectory(review.inbound())) {
            return List.of();
        }
        try (var files = Files.list(review.inbound())) {
            return files.filter(each -> each.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .map(
                            each -> {
                                try {
                                    final Map<?, ?> message =
                                            (Map<?, ?>)
                                                    org.fuin.porelo.wire.Json.parse(
                                                            Files.readString(each));
                                    return ((Map<?, ?>) message.get("metadata")).get("from");
                                } catch (IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                            })
                    .map(Object.class::cast)
                    .toList();
        }
    }

    /** Who is kept under one of the transport's state folders, as a map. */
    private static Map<?, ?> kept(final PoreloContext context, final String folder)
            throws IOException {
        final Path file =
                context.paths().xdg().state().resolve("transport/room/" + folder + "/p.json");
        return Files.isRegularFile(file)
                ? (Map<?, ?>) org.fuin.porelo.wire.Json.parse(Files.readString(file))
                : Map.of();
    }

    private Command only(final String verb) {
        final List<Command> found =
                runner.invocations().stream()
                        .filter(each -> each.arguments().contains(verb))
                        .toList();
        assertThat(found).as("exactly one '%s' was run", verb).hasSize(1);
        return found.getFirst();
    }

    private int execute(final PoreloContext context, final String... arguments) {
        final CommandLine command = PoreloCli.commandLine(context);
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(err, true));
        return command.execute(arguments);
    }

    @Test
    void aMachinesNameThatReadsAsAnOptionIsRefused() throws Exception {
        final PoreloContext context = unlockedVault();
        transport();
        final Project project = project(context, "guarded");

        assertThatThrownBy(() -> MachineTransports.admit(context, project, "--help"))
                .isInstanceOf(Conversations.Refused.class)
                .hasMessageContaining("not a machine's name");
        assertThatThrownBy(() -> MachineTransports.dismiss(context, project, "-x"))
                .isInstanceOf(Conversations.Refused.class);
        assertThat(runner.lines())
                .noneMatch(line -> line.contains(" admit") || line.contains(" dismiss"));
    }

    @Test
    void anOfflineProjectAdmitsNobody() throws Exception {

        // An offline project's messages never leave this machine.
        final PoreloContext context = context();
        transport();
        final Project project = project(context, "offline");

        assertThatThrownBy(() -> MachineTransports.admit(context, project, "host2"))
                .isInstanceOf(Conversations.Refused.class)
                .hasMessageContaining("offline");
        assertThatThrownBy(() -> MachineTransports.dismiss(context, project, "host2"))
                .isInstanceOf(Conversations.Refused.class)
                .hasMessageContaining("offline");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" admit"));
    }

    @Test
    void anOfflineSetupReachingAwayIsRefusedOnEveryPathNotOnlyAtEnroll() throws Exception {

        // Set up through the daemon or a join, it was checked nowhere: an offline project's
        // conversation could reach another server and the room was remembered.
        final PoreloContext context = unlockedVault();
        transport();
        runner.answering(
                " setup",
                "{\"conversation\":\"!room\",\"reaches\":[\"machine.example\"],"
                        + "\"secrets\":{\"POLLER\":\"poll-12345678\"}}");
        final Project project = project(context, "offline");

        assertThatThrownBy(() -> new TaskConversations(context).setUp(project))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("machine.example");
        assertThat(dir.resolve("state/porelo/transport/room/p.json"))
                .as("no room remembered from a refused setup")
                .doesNotExist();
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .secrets("room", "project/p"))
                .as("no secret kept that would start polling the server elsewhere")
                .isEmpty();
    }

    @Test
    void admitNamesOnlyTheMachineLetInAndWritesItsSecretToANewFileOfTheOwners() throws Exception {

        // This machine's own name appended after it would let this machine in instead; a token
        // printed to the terminal would sit in its scrollback.
        final PoreloContext context = unlockedVault();
        transport();
        runner.answering(
                " admit",
                "{\"admission\":{\"machine\":\"host2\",\"room\":\"!r\"},"
                        + "\"secrets\":{\"registration_token\":\""
                        + TOKEN
                        + "\"}}");
        project(context, "guarded");
        final Path into = dir.resolve("admission.json");

        final int code = execute(context, "talk", "admit", "p", "host2", "--into", into.toString());

        assertThat(code).as(err.toString()).isZero();
        final List<String> arguments = only("admit").arguments();
        assertThat(arguments.subList(arguments.indexOf("admit"), arguments.size()))
                .as("the admitted machine, and no other --machine")
                .containsExactly("admit", "--project", "p", "--machine", "host2");
        assertThat(out.toString() + err).as("no secret on the terminal").doesNotContain(TOKEN);
        assertThat(Files.readString(into)).as("the secret in the file").contains(TOKEN);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(into)))
                .isEqualTo("rw-------");
        assertThat(execute(context, "talk", "admit", "p", "host2", "--into", into.toString()))
                .as("an existing file is never replaced")
                .isEqualTo(73);
        only("admit");
        assertThat(
                        execute(
                                context,
                                "talk",
                                "admit",
                                "p",
                                "host3",
                                "--into",
                                dir.resolve("none/a.json").toString()))
                .as("nowhere to write it")
                .isEqualTo(73);
        assertThat(runner.lines())
                .as("no token is minted that nobody could keep")
                .noneMatch(line -> line.contains("host3"));
        try (var left = Files.list(dir)) {
            assertThat(left.map(each -> each.getFileName().toString()))
                    .as("nothing staged is left behind")
                    .noneMatch(name -> name.startsWith(".admission"));
        }
    }

    @Test
    void aRefusalsMessageWithholdsTheSecretsTheTransportWasGiven() throws Exception {

        // The message is what every caller prints; a transport echoing its environment put the
        // secret on the terminal.
        final PoreloContext context = unlockedVault(Map.of("ROOM_TOKEN", TOKEN));
        transport();
        runner.failing(" setup", 78, "cannot register with token " + TOKEN);
        project(context, "guarded");
        final TransportLifecycle lifecycle =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));

        assertThatThrownBy(
                        () ->
                                lifecycle.setup(
                                        "room",
                                        "p",
                                        Map.of("homeserver", "https://project.example"),
                                        false))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .satisfies(
                        ex ->
                                assertThat(ex.getMessage())
                                        .as("the secret withheld from the message")
                                        .doesNotContain(TOKEN)
                                        .contains("[withheld]"));
    }

    @Test
    void aSecretSplitByAnEscapeSequenceOrPrintedBeforeFailingIsWithheldToo() throws Exception {

        // Redacted before it was cleaned, a secret split by an escape sequence was whole again in
        // the cause; a password a failing verb printed was not among the secrets it was given.
        final PoreloContext context = unlockedVault(Map.of("ROOM_TOKEN", TOKEN));
        transport();
        runner.failing(
                " setup",
                78,
                "{\"login\":{\"password\":\"pw-SECRET-98765\"}}",
                "cannot register with machine-token-\u001b[31mSECRET-1234 and pw-SECRET-98765");
        project(context, "guarded");
        final TransportLifecycle lifecycle =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));

        assertThatThrownBy(
                        () ->
                                lifecycle.setup(
                                        "room",
                                        "p",
                                        Map.of("homeserver", "https://project.example"),
                                        false))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        ex -> {
                            assertThat(ex.getMessage() + ex.cause())
                                    .doesNotContain("SECRET")
                                    .doesNotContain("\u001b");
                        });
    }

    @Test
    void aTransportThatCannotRunIsARefusalAndAdmitSaysItNeedsTheVault() throws Exception {
        final PoreloContext shut = context();
        transport();
        final Project project = project(shut, "guarded");

        assertThatThrownBy(() -> MachineTransports.admit(shut, project, "host2"))
                .isInstanceOf(Conversations.Refused.class)
                .hasMessageContaining("needs the secrets it keeps");

        final PoreloContext context = unlockedVault();
        runner.timingOut(" dismiss ");
        assertThatThrownBy(() -> MachineTransports.dismiss(context, project, "host2"))
                .isInstanceOf(Conversations.Refused.class)
                .hasMessageContaining("could not dismiss");
    }

    @Test
    void aNameTheFileSystemRefusesIsFoundBeforeATokenIsMinted() throws Exception {
        final PoreloContext context = unlockedVault();
        transport();
        project(context, "guarded");

        assertThat(
                        execute(
                                context,
                                "talk",
                                "admit",
                                "p",
                                "host2",
                                "--into",
                                dir.resolve("x".repeat(300) + ".json").toString()))
                .isEqualTo(73);
        assertThat(runner.lines()).noneMatch(line -> line.contains(" admit"));
        try (var left = Files.list(dir)) {
            assertThat(left.map(each -> each.getFileName().toString()))
                    .noneMatch(name -> name.startsWith(".admission"));
        }
    }

    private static TransportConversations.Member member(
            String container, Mailbox mailbox, String project, String scheme) {
        return member(container, mailbox, project, scheme, null);
    }

    private static TransportConversations.Member member(
            String container,
            Mailbox mailbox,
            String project,
            String scheme,
            @org.jspecify.annotations.Nullable String display) {
        return new TransportConversations.Member(
                container,
                mailbox,
                project,
                scheme,
                display,
                org.fuin.porelo.runtime.ContainerName.taskIn(project, container));
    }
}
