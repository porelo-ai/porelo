package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.signing.HostKey;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

/** Shared fixtures for the split command tests. */
abstract class TransportConversationsSupport {

    static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    /** One empty vault for the class, sealed once with the production cost; each test copies it. */
    static Path sealedVault;

    @BeforeAll
    static void sealVault(@TempDir final Path shared) {
        sealedVault = shared.resolve("vault");
        new org.fuin.porelo.vault.VaultFile(sealedVault).write(Map.of(), PASSPHRASE);
    }

    /** Gives a test its own copy of the empty vault. */
    static void emptyVault(final PoreloContext context) throws IOException {
        Files.copy(
                sealedVault,
                context.vault().path(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    @TempDir Path dir;

    /** The server the transport runs for the account, which a project file never names. */
    final String ownServer = "https://example.org";

    /**
     * A transport that says, to a {@code settings} call, the instance a person's token is held at:
     * the one the settings' server names, else its own, as the real one reads it, and none for a
     * socket.
     */
    final FakeCommandRunner runner =
            new TransportTestRunner() {
                @Override
                public org.fuin.porelo.core.process.CommandResult run(
                        final org.fuin.porelo.core.process.Command command) {
                    final String refused = gateOnly ? gateOnlyRefusal(command.arguments()) : null;
                    if (refused != null) {
                        // Recorded as run, as the transport ran and refused it.
                        super.run(command);
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 64, "", refused);
                    }
                    final String line = String.join(" ", command.arguments());
                    if (line.contains(" settings") && command.input() != null) {
                        final Object read =
                                org.fuin.porelo.contracts.base.Json.parse(command.input());
                        final Map<?, ?> top = read instanceof Map<?, ?> map ? map : Map.of();
                        final Map<?, ?> named =
                                top.get("settings") instanceof Map<?, ?> inner ? inner : top;
                        final Object given =
                                named.get("homeserver") != null
                                        ? named.get("homeserver")
                                        : named.get("server") != null
                                                ? named.get("server")
                                                : ownServer;
                        final String instance =
                                org.fuin.porelo.app.kernel.LentEntry.invitationInstance(given);
                        answering(
                                " settings",
                                instance == null ? "{}" : "{\"person\":\"" + instance + "\"}");
                    }
                    return super.run(command);
                }
            };

    /** Whether the runner stands in for the gate-only transport, which refuses as it does. */
    boolean gateOnly;

    /** A join answered as the gate-only transport answers it: where, who and which room. */
    static final String JOINED_ALICE =
            "{\"where\":{\"homeserver\":\"https://example.org\"},\"user\":\"@alice\","
                    + "\"room\":\"!r\"}";

    static final java.util.Set<String> CONVERSATION_VERBS =
            java.util.Set.of("setup", "enroll", "retire", "join", "part", "members", "close");

    /**
     * Says why the gate-only transport ends 64 on these arguments, as its usage refusal: a
     * conversation's verb that names no conversation, a join with an option it no longer takes, or
     * any verb asked to keep to the loopback; {@code null} when it takes them.
     */
    static @org.jspecify.annotations.Nullable String gateOnlyRefusal(final List<String> arguments) {
        final int limits = arguments.indexOf("--limits");
        if (limits < 0 || arguments.size() <= limits + 2) {
            return null;
        }
        final List<String> verb = arguments.subList(limits + 2, arguments.size());
        if (verb.contains("--loopback-only")) {
            return "unknown option --loopback-only";
        }
        if ("clear".equals(verb.getFirst()) && !verb.contains("--project")) {
            return "clear needs --project <name>";
        }
        if (CONVERSATION_VERBS.contains(verb.getFirst()) && !verb.contains("--conversation")) {
            return verb.getFirst() + " needs --conversation <name>";
        }
        if ("setup".equals(verb.getFirst())
                && !(verb.contains("--project") && verb.contains("--login"))) {
            return "setup needs --project, --conversation and --login";
        }
        if ("join".equals(verb.getFirst())) {
            for (final String gone : List.of("--reset", "--token", "--display")) {
                if (verb.contains(gone)) {
                    return "unknown option " + gone;
                }
            }
        }
        return null;
    }

    static final Chat PLAN = new Chat("p", "plan-1");

    static TransportLifecycle lifecycle(final PoreloContext context) {
        return TransportLifecycle.of(
                TransportLifecycle.Parts.of(context),
                TransportDirectory.of(context.paths().messaging()));
    }

    TalkReply join(final PoreloContext context, final String conversation) {
        return talk(context, "join", "-p", "p", "--conversation", conversation, "alice");
    }

    TalkReply members(final PoreloContext context, final String conversation) {
        return talk(context, "members", "-p", "p", "--conversation", conversation);
    }

    TalkReply remove(final PoreloContext context, final String conversation) {
        return talk(context, "remove", "-p", "p", "--conversation", conversation, "alice");
    }

    static void refusedAs(final TalkReply joined, final TalkReply reply) {
        assertThat(reply.err()).as("the same state has join's explanation").isEqualTo(joined.err());
        assertThat(reply.code()).as("and join's exit").isEqualTo(joined.code());
    }

    PoreloContext removalContext(String securityClass, boolean offersPart) throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,\"takes\":[\"login\"],\"conversations\":true,\"lifecycle\":[\"setup\",\"join\",\"settings\""
                        + (offersPart ? ",\"part\"" : "")
                        + "]}");
        runner.answering(
                " setup ",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering(" join ", JOINED_ALICE);
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        final String yaml =
                "project:\n  name: p\n  security_class: "
                        + securityClass
                        + "\nimage:\n  from: ubuntu:24.04\nmail:\n  transports:\n    room: {}\n";
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, yaml);
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("p", file);
        new TaskConversations(context)
                .join(context, project(securityClass), new Chat("p", "plan-1"), "alice");
        final Map<String, String> members =
                new LinkedHashMap<>(
                        Conversations.members(
                                context, project(securityClass), new Chat("p", "plan-1")));
        members.put("bob", "@bob");
        Files.writeString(memberFile(context), org.fuin.porelo.contracts.base.Json.write(members));
        return context;
    }

    Path memberFile(PoreloContext context) {
        return context.paths().xdg().state().resolve("transport/room/members/p/plan-1.json");
    }

    record TalkReply(int code, String out, String err) {}

    TalkReply talk(PoreloContext context, String... arguments) {
        final var out = new java.io.StringWriter();
        final var err = new java.io.StringWriter();
        final var cli = new picocli.CommandLine(new TalkCommand(), new PoreloFactory(context));
        cli.setOut(new java.io.PrintWriter(out));
        cli.setErr(new java.io.PrintWriter(err));
        return new TalkReply(cli.execute(arguments), out.toString(), err.toString());
    }

    /** A room whose transport shows the name it is given for each task, set up for project p. */
    TransportLifecycle room() throws Exception {
        return room("{\"TASK\":\"t-1\"}");
    }

    /** The stand-in transport, its enroll printing these task secrets. */
    TransportLifecycle room(final String taskSecrets) throws Exception {
        return room(taskSecrets, "{\"POLLER\":\"p-1\"}", false);
    }

    /** The stand-in transport, whose enroll says the task leaves its room when it stops. */
    TransportLifecycle roomLeaving() throws Exception {
        return room("{\"TASK\":\"t-1\"}", "{\"POLLER\":\"p-1\"}", true);
    }

    /** The stand-in transport, its setup printing these project secrets, its enroll these. */
    TransportLifecycle room(
            final String taskSecrets, final String projectSecrets, final boolean leaves)
            throws Exception {
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"display\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                "setup",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":"
                        + projectSecrets
                        + ",\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering(
                "enroll", "{\"secrets\":" + taskSecrets + (leaves ? ",\"leaves\":true" : "") + "}");
        runner.answering(" retire ", "{}");
        final PoreloContext context = context().asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        lifecycle.setup("room", new Chat("p", "plan-1"), Map.of());
        return lifecycle;
    }

    /** The name each enroll so far handed the transport, in order. */
    List<String> shown() {
        return runner.invocations().stream()
                .map(org.fuin.porelo.core.process.Command::arguments)
                .filter(arguments -> arguments.contains("enroll"))
                .map(
                        arguments ->
                                arguments.contains("--display")
                                        ? arguments.get(arguments.indexOf("--display") + 1)
                                        : "")
                .toList();
    }

    /**
     * Writes the names the room already shows the project's tasks by, as earlier enrolls kept them.
     */
    void holding(final Map<String, String> names) throws IOException {
        final Path file =
                context().paths().xdg().state().resolve("transport/room/displays/p/plan-1.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, org.fuin.porelo.contracts.base.Json.write(names));
    }

    /** Records a task made under the new container name, with its own task name. */
    void recorded(final PoreloContext context, final String container, final String task)
            throws IOException {
        LegacyTaskFixture.record(context, container, "p", "b".repeat(64));
        LegacyTaskFixture.inConversation(context, container, "plan-1");
        final Path sidecar = context.paths().tasks().taskRecord(container).resolve("sidecar.json");
        Files.writeString(
                sidecar, Files.readString(sidecar).replace("{", "{\"task\":\"" + task + "\","));
    }

    /** The task name each call of a verb so far handed the transport, in order. */
    List<String> tasksGiven(final String verb) {
        return runner.invocations().stream()
                .map(org.fuin.porelo.core.process.Command::arguments)
                .filter(arguments -> arguments.contains(verb) && arguments.contains("--task"))
                .map(arguments -> arguments.get(arguments.indexOf("--task") + 1))
                .toList();
    }

    /**
     * A transport whose account is made per server: it refuses another server's account as a reset,
     * answers a settings call with the server as the person's instance, and records the account
     * each clear was handed.
     */
    org.fuin.porelo.core.process.CommandRunner serversTransport(
            final List<String> cleared, final List<String> asked) {
        return command -> {
            final List<String> arguments = command.arguments();
            final Object read =
                    command.input() == null
                            ? Map.of()
                            : org.fuin.porelo.contracts.base.Json.parse(command.input());
            final Map<?, ?> top = read instanceof Map<?, ?> map ? map : Map.of();
            final Object server =
                    top.get("settings") instanceof Map<?, ?> named
                            ? named.get("homeserver")
                            : top.get("homeserver");
            if (arguments.contains("describe")) {
                return new org.fuin.porelo.core.process.CommandResult(
                        command,
                        0,
                        "{"
                                + TransportFixture.named(command)
                                + "\"scheme\":\"room\",\"poll\":true,"
                                + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"settings\",\"clear\"]}",
                        "");
            }
            if (arguments.contains("settings")) {
                asked.add(String.valueOf(server));
                if ("refused".equals(server)) {
                    return new org.fuin.porelo.core.process.CommandResult(
                            command, 0, "{\"refused\":[\"no such server\"]}", "");
                }
                final String text = String.valueOf(server);
                return new org.fuin.porelo.core.process.CommandResult(
                        command,
                        0,
                        text.startsWith("inst:")
                                ? "{\"instance\":\"" + text.substring(5) + "\"}"
                                : "{\"person\":\"" + server + "\"}",
                        "");
            }
            if (arguments.contains("clear")) {
                if (!arguments.contains("--project")) {
                    // As the gate-only transport: every verb names its project.
                    return new org.fuin.porelo.core.process.CommandResult(
                            command, 64, "", "clear needs --project <name>");
                }
                // Which secrets each clear was handed: the one account's, and any relay's by name.
                cleared.add(
                        command.environment().get("ADMIN")
                                + " "
                                + arguments.get(arguments.indexOf("--project") + 1)
                                + java.util.stream.Stream.of("POLLER", "TASK")
                                        .filter(command.environment()::containsKey)
                                        .map(key -> " +" + key)
                                        .collect(java.util.stream.Collectors.joining()));
                return new org.fuin.porelo.core.process.CommandResult(
                        command, 0, "{\"removed\":[\"gone\"]}", "");
            }
            final String own = "acct-" + server;
            final String held = command.environment().get("ADMIN");
            if (held != null && !held.equals(own)) {
                return new org.fuin.porelo.core.process.CommandResult(
                        command,
                        78,
                        "",
                        "the homeserver was reset: its provisioning account is gone");
            }
            return new org.fuin.porelo.core.process.CommandResult(
                    command,
                    0,
                    arguments.contains("setup")
                            ? "{\"account\":{\"ADMIN\":\""
                                    + own
                                    + "\"},\"secrets\":{\"POLLER\":\"p-"
                                    + server
                                    + "\"},\"conversation\":\"!room\","
                                    + "\"reaches\":[\"127.0.0.1\"]}"
                            : "{\"secrets\":{\"TASK\":\"t-" + server + "\"}}",
                    "");
        };
    }

    PoreloContext serving;

    /** The names of the account records the transport has in the vault. */
    java.util.Set<String> accounts() {
        serving.vaultEntries().drop();
        final java.util.Set<String> found = new java.util.TreeSet<>();
        serving.vaultEntries()
                .read(serving.vault(), serving.opener().orElseThrow())
                .keySet()
                .forEach(
                        name -> {
                            if (name.startsWith("transport/room/account")) {
                                found.add(name.substring("transport/room/".length()));
                            }
                        });
        return found;
    }

    /** Puts a record in the vault where an account for the whole transport was once kept. */
    void keepOldAccount(final String json) {
        serving.vault()
                .update(
                        serving.opener().orElseThrow(),
                        all -> {
                            all.put(
                                    "transport/room/account",
                                    org.fuin.porelo.vault.VaultEntry.of(json));
                            return all;
                        });
        serving.vaultEntries().drop();
    }

    /** A lifecycle over the stand-in, with an opened empty vault. */
    TransportLifecycle serversLifecycle(final org.fuin.porelo.core.process.CommandRunner transport)
            throws Exception {
        final PoreloContext context = context(transport).asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        serving = context;
        return TransportLifecycle.of(
                TransportLifecycle.Parts.of(context),
                TransportDirectory.of(context.paths().messaging()));
    }

    /** The secrets a call was handed, in its environment or on its standard input. */
    static Map<String, String> handedSecrets(final org.fuin.porelo.core.process.Command command) {
        final Map<String, String> handed = new java.util.LinkedHashMap<>(command.environment());
        final String input = command.input();
        if (input != null
                && org.fuin.porelo.contracts.base.Json.parse(input) instanceof Map<?, ?> top
                && top.get("secrets") instanceof Map<?, ?> secrets) {
            secrets.forEach((key, value) -> handed.put(String.valueOf(key), String.valueOf(value)));
        }
        return handed;
    }

    void answerToHelpers(int exit, boolean onInput) throws Exception {
        final String line =
                "This is Porelo's technical account; it passes your messages on to the tasks and does not answer itself. Mention a task to reach it.";
        final List<Path> temporary = new java.util.ArrayList<>();
        final List<byte[]> answers = new java.util.ArrayList<>();
        final List<String> signatures = new java.util.ArrayList<>();
        final List<String> shown = new java.util.ArrayList<>();
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"persons\":true,\"shown\":true,\"mention\":true,\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"join\"]"
                        + input(onInput)
                        + "}");
        runner.answering(
                "setup",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!room-p\",\"reaches\":[\"127.0.0.1\"]}");
        runner.answering("enroll", "{\"secrets\":{\"TASK\":\"t-1\"},\"address\":\"@review\"}");
        runner.answering("join", JOINED_ALICE);
        runner.failing(" send ", exit, exit == 0 ? "" : "the homeserver is busy");
        final PoreloContext context =
                context(
                                command -> {
                                    final List<String> wrapped = command.arguments();
                                    final int boundary = wrapped.indexOf("--");
                                    final List<String> arguments =
                                            boundary < 0
                                                    ? wrapped
                                                    : wrapped.subList(boundary + 1, wrapped.size());
                                    final int send = arguments.indexOf("send");
                                    if (send >= 0) {
                                        try {
                                            final Path message = Path.of(arguments.get(send + 1));
                                            final Path signature = Path.of(arguments.get(send + 2));
                                            final Path shownFile =
                                                    Path.of(
                                                            arguments.get(
                                                                    arguments.indexOf("--shown")
                                                                            + 1));
                                            temporary.addAll(
                                                    List.of(message, signature, shownFile));
                                            answers.add(Files.readAllBytes(message));
                                            signatures.add(Files.readString(signature));
                                            shown.add(Files.readString(shownFile));
                                        } catch (IOException ex) {
                                            throw new java.io.UncheckedIOException(ex);
                                        }
                                    }
                                    return runner.run(command);
                                })
                        .asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        lifecycle.setup("room", new Chat("p", "plan-1"), Map.of());
        lifecycle.enroll("room", new Chat("p", "plan-1"), "porelo-p-review", Map.of());
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                mail:
                  transports:
                    room: {}
                """);
        new ProjectRegistry(context.paths().projects().projectRegistry())
                .remember("p", projectFile);
        new TaskConversations(context)
                .join(context, project("guarded"), new Chat("p", "plan-1"), "alice");
        assertThat(lifecycle.people("room", new Chat("p", "plan-1")))
                .as("the fixture admits the sender")
                .containsEntry("alice", "@alice");
        final var key = HostKey.loadOrCreate(context.paths().messaging().messageKey(), "fixture");
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/inbound/p/plan-1"));
        final String name = "arrival--room-person-helper.json";
        Files.writeString(
                inbound.resolve(name),
                "{\"sender\":\"@alice\",\"body\":\"Who are you?\",\"to\":[],\"helpers\":true}");
        final List<TransportConversations.Member> members =
                List.of(
                        member("porelo-p-review", review, "p", "room"),
                        member("porelo-p-build", build, "p", "room"));
        final TransportConversations conversations =
                new TransportConversations(
                        TransportConversations.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));

        final TransportConversations.Outcome outcome = conversations.pass(members);
        conversations.pass(members);

        final List<org.fuin.porelo.core.process.Command> sends =
                runner.invocations().stream()
                        .filter(command -> command.arguments().contains("send"))
                        .toList();
        assertThat(sends).as("the relay answers exactly once and never queues a retry").hasSize(1);
        final var sent = sends.getFirst();
        handed(sent, onInput, "POLLER", "p-1");
        notHanded(sent, "ADMIN");
        notHanded(sent, "TASK");
        assertThat(sent.arguments())
                .as("the answer goes to the project's room and mentions its author")
                .containsSubsequence("--to", "!room-p")
                .containsSubsequence("--mention", "@alice");
        assertThat(shown)
                .as("the host supplies the standard line while send runs")
                .containsExactly(line);
        final Map<?, ?> answer =
                (Map<?, ?>)
                        org.fuin.porelo.contracts.base.Json.parse(
                                new String(answers.getFirst(), StandardCharsets.UTF_8));
        assertThat(((Map<?, ?>) answer.get("metadata")).get("from"))
                .as("Porelo speaks for its own technical account")
                .isEqualTo("porelo");
        assertThat(((Map<?, ?>) answer.get("metadata")).get("to"))
                .as("the answer addresses the person's account")
                .isEqualTo("@alice");
        assertThat(
                        TransportSend.shown(
                                new String(answers.getFirst(), StandardCharsets.UTF_8), "porelo"))
                .as("the signed message holds the same standard line")
                .isEqualTo(line);
        final byte[] signer = org.fuin.porelo.vault.SshSignature.signerOf(signatures.getFirst());
        assertThat(signer).as("the answer is signed").isNotNull();
        assertThat(
                        org.fuin.porelo.vault.SshSignature.verify(
                                answers.getFirst(),
                                signatures.getFirst(),
                                signer,
                                MessageIntake.NAMESPACE))
                .as("a key of its own signs the exact answer bytes")
                .isTrue();
        assertThat(signer).as("never this machine's message key").isNotEqualTo(key.keyBlob());
        assertThat(outcome.handed()).as("no task is handed the helper mention").isEmpty();
        for (final Mailbox mailbox : List.of(review, build)) {
            try (var files = Files.walk(mailbox.root())) {
                assertThat(files.filter(Files::isRegularFile))
                        .as("no task gains a message or queued answer")
                        .isEmpty();
            }
        }
        try (var files = Files.list(inbound)) {
            assertThat(files).as("the person file and all answer files are removed").isEmpty();
        }
        assertThat(temporary)
                .as("message, signature and shown line were supplied")
                .hasSize(3)
                .allSatisfy(
                        file ->
                                assertThat(file)
                                        .as("an answer file is removed after sending")
                                        .doesNotExist());
        assertThat(outcome.failures())
                .as("the hand-out says whether the person was answered")
                .contains(
                        exit == 0
                                ? "answered " + name + ": it named only the room's helpers"
                                : "could not answer "
                                        + name
                                        + ": the transport refused it, exit 75");
    }

    /** Two guarded projects, p and q, each with its room set up and its secrets in the vault. */
    PoreloContext twoProjects(final FakeCommandRunner supplied) throws Exception {
        supplied.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"poll\":true,\"conversations\":true,\"lifecycle\":[\"setup\"]}");
        supplied.answering(
                "setup",
                "{\"secrets\":{\"POLLER\":\"p-1\"},\"conversation\":\"!r\","
                        + "\"reaches\":[\"127.0.0.1\"]}");
        final PoreloContext context = supplied(supplied).asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        emptyVault(context);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        final TransportLifecycle lifecycle =
                TransportLifecycle.of(
                        TransportLifecycle.Parts.of(context),
                        TransportDirectory.of(context.paths().messaging()));
        for (final String name : List.of("p", "q")) {
            lifecycle.setup("room", new Chat(name, "plan-1"), Map.of());
            final Path file = dir.resolve(name + ".yml");
            Files.writeString(
                    file,
                    "project: {name: "
                            + name
                            + ", security_class: guarded}\nimage: {from: 'ubuntu:24.04'}\n");
            new ProjectRegistry(context.paths().projects().projectRegistry()).remember(name, file);
        }
        LegacyTaskFixture.record(context, "porelo-q-review", "q", "b".repeat(64));
        LegacyTaskFixture.inConversation(context, "porelo-q-review", "plan-1");
        for (final String name : List.of("p", "q")) {
            assertThat(lifecycle.secrets("room", "project/" + name + "/plan-1"))
                    .as("the fixture keeps the secrets of project %s", name)
                    .isNotEmpty();
        }
        return context;
    }

    /** One word for a project's tasks, left by its transport's earlier poll. */
    static Path arrival(final PoreloContext context, final String project) throws IOException {
        final Path inbound =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .state()
                                .resolve("transport/room/inbound/" + project + "/plan-1"));
        Files.writeString(inbound.resolve(project + "-arrival.json"), "{\"body\":\"hi\"}");
        return inbound;
    }

    PoreloContext context() throws IOException {
        return context(runner);
    }

    PoreloContext context(final org.fuin.porelo.core.process.CommandRunner runner)
            throws IOException {
        return supplied(TransportTestRunner.fake(runner));
    }

    /** A context whose runner supplies its own programs and resolver. */
    PoreloContext supplied(final org.fuin.porelo.core.process.CommandRunner runner)
            throws IOException {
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
        // An adapter the directory finds: its name after the prefix is the scheme.
        final Path adapters = Files.createDirectories(dir.resolve("data/porelo/adapters"));
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        for (String container :
                List.of(
                        "porelo-p-a",
                        "porelo-p-b",
                        "porelo-p-build",
                        "porelo-p-c",
                        "porelo-p-d",
                        "porelo-p-fix",
                        "porelo-p-fix-login",
                        "porelo-p-main",
                        "porelo-p-other",
                        "porelo-p-pi",
                        "porelo-p-pi-2",
                        "porelo-p-review",
                        "porelo-p-scout",
                        "porelo-p-t",
                        "porelo-p-unit",
                        "porelo-p-write",
                        "porelo-p-writer",
                        "porelo-p-x",
                        "porelo-p-y")) {
            LegacyTaskFixture.record(context, container, "p", "a".repeat(64));
            LegacyTaskFixture.inConversation(context, container, "plan-1");
        }
        return context;
    }

    static Project project(String securityClass) {
        return ProjectReader.read(
                new java.io.StringReader(
                        """
                project:
                  name: "p"
                  security_class: "%s"
                image:
                  from: "ubuntu:24.04"
                mail:
                  transports:
                    room: {}
                  peers:
                    reviewer: { address: "room:", trust: vouched }
                """
                                .formatted(securityClass)),
                "test");
    }

    Mailbox mailbox(String container) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("mail").resolve(container));
        mailbox.create();
        return mailbox;
    }

    static void message(Path directory, String name, Object to) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(
                directory.resolve(name),
                org.fuin.porelo.contracts.base.Json.write(
                        Map.of(
                                "role",
                                MessageIntake.AGENT,
                                "metadata",
                                Map.of("to", to),
                                "body",
                                "hi")),
                StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(name + ".sig"), "sig", StandardCharsets.UTF_8);
    }

    static Stream<Object> namedTaskRecipients() {
        return Stream.of(
                "porelo-p-review",
                "review",
                "Agent Review",
                List.of("review"),
                List.of("", "Agent Review", " "));
    }

    static Stream<Object> otherRecipients() {
        return Stream.of(
                "someone-on-another-machine",
                "porelo-q-review",
                "alice",
                "Review",
                "Agent review",
                "@porelo-p-review:example.org",
                "task:p:review",
                " review ",
                "Agent Review ",
                "",
                List.of());
    }

    /** The field of a transport that takes its secrets on its input, or nothing. */
    static String input(boolean onInput) {
        return onInput ? ",\"secrets\":\"input\"" : "";
    }

    /**
     * Asserts a secret reached the transport the way it takes it: on its input, then never in its
     * environment, where another process of the account reads it - or as before, in its
     * environment.
     */
    static void handed(
            org.fuin.porelo.core.process.Command command,
            boolean onInput,
            String name,
            String value) {
        if (onInput) {
            assertThat(command.environment())
                    .as("%s kept out of the environment of %s", name, command.describe())
                    .doesNotContainKey(name)
                    .doesNotContainValue(value);
            assertThat(command.input())
                    .as("%s on the input of %s", name, command.describe())
                    .contains("\"secrets\":{")
                    .contains("\"" + name + "\":\"" + value + "\"");
        } else {
            assertThat(command.environment())
                    .as("%s in the environment of %s", name, command.describe())
                    .containsEntry(name, value);
        }
    }

    /** Asserts a secret reached the transport in no way at all. */
    static void notHanded(org.fuin.porelo.core.process.Command command, String name) {
        assertThat(command.environment()).doesNotContainKey(name);
        assertThat(String.valueOf(command.input())).doesNotContain("\"" + name + "\"");
    }

    static TransportConversations.Member member(
            String container, Mailbox mailbox, String project, String scheme) {
        return member(container, mailbox, project, scheme, null);
    }

    static TransportConversations.Member member(
            String container,
            Mailbox mailbox,
            String project,
            String scheme,
            @org.jspecify.annotations.Nullable String display) {
        return new TransportConversations.Member(
                container,
                mailbox,
                new Chat(project, "plan-1"),
                scheme,
                display,
                org.fuin.porelo.core.project.ContainerName.taskIn(project, container));
    }
}
