package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A transport is read from its describe, and one Porelo does not understand is refused by name. */
class TransportDescriptionTest {

    private static final Path ADAPTER = Path.of("/usr/libexec/porelo/adapters/room/adapter");

    private static final List<Contract> LATER_TRANSPORT =
            List.of(
                    new Contract(
                            "transport",
                            "Transport",
                            1,
                            2,
                            List.of(
                                    new Function("send", true, 0, List.of()),
                                    new Function("members", false, 2, List.of()))));

    @Test
    void anOlderMinorIsUsedAndItsMissingFunctionIsNeverCalled(
            @org.junit.jupiter.api.io.TempDir final Path dir) throws Exception {
        final Path executable = minorTransport(dir, 1);
        final CommandRunner runner =
                TransportTestRunner.processes(new ProcessCommandRunner(), dir.resolve("tools"));
        final TransportDescription read =
                TransportDescription.required(
                        runner, executable, LimitFactors.DEFAULT, LATER_TRANSPORT);
        final var common = java.util.Objects.requireNonNull(read.description());

        assertThat(common.service("transport").orElseThrow().minor()).isEqualTo(1);
        assertThat(common.serves("transport", "members")).isFalse();
        assertThat(read.offers("members")).isFalse();
        assertThat(read.takes(TransportInput.INPUT)).isTrue();
        assertThatThrownBy(() -> read.requireServes("members"))
                .isInstanceOf(FunctionNotSupported.class)
                .hasMessageContaining("room")
                .hasMessageContaining("members");

        final PoreloContext context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0);
        final TransportDirectory transports =
                new TransportDirectory(List.of()) {
                    @Override
                    public Map<String, Path> byName() {
                        return Map.of("room", executable);
                    }
                };
        final TransportVerbs verbs =
                TransportVerbs.of(runner, LimitFactors.DEFAULT).reaching(List.of(), true);
        final TransportRun execution =
                new TransportRun(
                        TransportLifecycle.Parts.of(context),
                        transports,
                        verbs,
                        (scheme, settings) -> null);

        assertThat(execution.run("room", read, Map.of(), Map.of(), verbs, "send").get("ok"))
                .isEqualTo(Boolean.TRUE);
        assertThatThrownBy(() -> execution.run("room", read, Map.of(), Map.of(), verbs, "members"))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("room")
                .hasMessageContaining("members");
        assertThat(Files.readAllLines(dir.resolve("calls.log")))
                .containsExactly("describe", "send");
    }

    @Test
    void aHigherMinorIsRefusedBeforeAnyTransportVerb(
            @org.junit.jupiter.api.io.TempDir final Path dir) throws IOException {
        final Path executable = minorTransport(dir, 3);
        final CommandRunner runner =
                TransportTestRunner.processes(new ProcessCommandRunner(), dir.resolve("tools"));

        assertThatThrownBy(
                        () ->
                                TransportDescription.required(
                                        runner, executable, LimitFactors.DEFAULT, LATER_TRANSPORT))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.TOO_NEW))
                .hasMessage(
                        "The adapter room describes Transport 1.3; this Porelo serves Transport 1.0"
                                + " to 1.2");
        assertThat(Files.readAllLines(dir.resolve("calls.log"))).containsExactly("describe");
    }

    private static Path minorTransport(final Path dir, final int minor) throws IOException {
        final Path executable = dir.resolve("room/adapter");
        Files.createDirectories(executable.getParent());
        final String json =
                described("[\"send\"]", "\"secrets\":\"input\",")
                        .replace("\"version\":\"1.0\"", "\"version\":\"1." + minor + "\"");
        Files.writeString(
                executable,
                "#!/bin/sh\n"
                        + "if [ \"$1\" = --limits ]; then shift 2; fi\n"
                        + "echo \"$1\" >> '"
                        + dir.resolve("calls.log")
                        + "'\n"
                        + "case \"$1\" in\ndescribe) cat <<'EOF'\n"
                        + json
                        + "\nEOF\n;;\n*) cat > /dev/null\necho '{\"ok\":true}';;\nesac\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    private static String described(final String functions, final String own) {
        return "{\"adapter\":\"room\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\","
                + "\"version\":\"1.0\",\"functions\":"
                + functions
                + ",\"credentialKinds\":[\"token\"]}],"
                + own
                + "\"hosts\":[]}";
    }

    @Test
    void aDescribeNamingNoServiceIsRefusedNamingTheProgram() {
        // Harm: the old shape grants polling and attestation to a program that never said what it
        // is.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        "{\"scheme\":\"room\",\"poll\":true,\"attests\":[\"owner\"]}"))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("adapters/room/adapter");
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        "{\"adapter\":\"room\",\"services\":[],\"scheme\":\"room\"}"))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("names no service");
    }

    @Test
    void anUnknownContractVersionIsRefusedAsUnknown() {
        // Harm: a transport of another version is driven with verbs it may not take.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        described("[\"send\"]", "")
                                                .replace(
                                                        "\"version\":\"1.0\"",
                                                        "\"version\":\"2.0\"")))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.VERSION_UNKNOWN));
    }

    @Test
    void aTransportWithoutSendIsRefusedAsLackingIt() {
        assertThatThrownBy(() -> TransportDescription.read(ADAPTER, described("[\"poll\"]", "")))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.LACKS_FUNCTION));
    }

    @Test
    void aTransportAnnouncingWhatItsFunctionsLeaveOutIsRefused() {
        // Harm: a transport saying it polls, with no poll function, is polled with a verb it never
        // named.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER, described("[\"send\"]", "\"poll\":true,")))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("poll");
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        described(
                                                "[\"send\"]",
                                                "\"conversations\":true,\"lifecycle\":[\"setup\"],")))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("setup");
    }

    @Test
    void aFunctionLeftOutIsNeverOfferedAndIsNamedWhenNeeded() {
        final TransportDescription read =
                TransportDescription.read(ADAPTER, described("[\"send\"]", ""));

        assertThat(read.offers("setup")).isFalse();
        assertThatThrownBy(() -> read.requireServes("join"))
                .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                .hasMessageContaining("join")
                .hasMessageContaining("room");
        read.requireServes("send");
    }

    @Test
    void aDescribeCallingItselfByAnotherNameThanItsFilesIsRefused() {
        // Harm: a program placed as one transport describes itself as another and is driven as it.
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER,
                                        described("[\"send\"]", "")
                                                .replace("\"room\"", "\"chat\"")))
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("chat")
                .hasMessageContaining("room");
    }

    @Test
    void aSocketsAndKeepsClaimOfTheRightShapeIsAccepted() {
        assertThat(
                        TransportDescription.read(
                                ADAPTER,
                                described(
                                        "[\"send\"]",
                                        "\"sockets\":[{\"role\":\"main\",\"path\":\"/run/x/y.sock\"}],"
                                                + "\"keeps\":{\"backup\":[\"backup\",\"<dir>\"],"
                                                + "\"restore\":[\"restore\",\"<dir>\"]},")))
                .isNotNull();
    }

    @Test
    void theSocketsAClaimReportsAreReadByRoleInOrder() {
        assertThat(
                        TransportDescription.sockets(
                                described(
                                        "[\"send\"]",
                                        "\"sockets\":[{\"role\":\"client\",\"path\":\"/run/x/c.sock\"},"
                                                + "{\"role\":\"admin\",\"path\":\"/run/x/a.sock\"}],")))
                .containsExactly(
                        java.util.Map.entry("client", Path.of("/run/x/c.sock")),
                        java.util.Map.entry("admin", Path.of("/run/x/a.sock")));
        assertThat(TransportDescription.sockets(described("[\"send\"]", ""))).isEmpty();
    }

    @Test
    void anInstalledTransportIsAskedForItsSocketsByRunningItsDescribe(
            @org.junit.jupiter.api.io.TempDir final Path dir) throws java.io.IOException {
        final Path executable = dir.resolve("room/adapter");
        java.nio.file.Files.createDirectories(executable.getParent());
        java.nio.file.Files.writeString(
                executable,
                "#!/bin/sh\ncat <<'EOF'\n"
                        + described(
                                "[\"send\"]",
                                "\"sockets\":[{\"role\":\"client\",\"path\":\"/run/x/c.sock\"}],")
                        + "\nEOF\n");
        java.nio.file.Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));

        final org.fuin.porelo.core.process.ProcessCommandRunner real =
                new org.fuin.porelo.core.process.ProcessCommandRunner();
        final java.util.List<String> asked = new java.util.ArrayList<>();
        assertThat(
                        TransportDescription.socketsOf(
                                command -> {
                                    // The transport's own command, without the fence around it:
                                    // the fence runs the machine's pasta, whose options differ by
                                    // version, and this test is about reading the answer.
                                    final java.util.List<String> arguments = command.arguments();
                                    if (arguments.getLast().equals("--help")) {
                                        // The fence's question about pasta's options is answered
                                        // here, so the machine's pasta is never run.
                                        return new org.fuin.porelo.core.process.CommandResult(
                                                command,
                                                0,
                                                "Usage: pasta [OPTION]...\n  --map-host-loopback ADDR\n",
                                                "");
                                    }
                                    asked.add(arguments.get(0));
                                    return real.run(
                                            org.fuin.porelo.core.process.Command.of(
                                                    arguments.subList(
                                                            arguments.lastIndexOf("--") + 1,
                                                            arguments.size())));
                                },
                                executable,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT))
                .containsExactly(java.util.Map.entry("client", Path.of("/run/x/c.sock")));
        assertThat(asked)
                .as("the describe is asked inside the fence")
                .singleElement()
                .satisfies(program -> assertThat(program).endsWith("pasta"));
    }

    @Test
    void aMisshapenSocketsOrKeepsClaimRefusesTheDescribeAsAWhole() {
        // Harm: the host that sets a transport up reads these; half a claim must not be guessed at.
        for (final String own :
                java.util.List.of(
                        "\"sockets\":{},",
                        "\"sockets\":[{\"role\":\"main\",\"path\":\"relative\"}],",
                        "\"sockets\":[{\"path\":\"/run/x\"}],",
                        "\"sockets\":[{\"role\":\"a\",\"path\":\"/run/x/../y\"}],",
                        "\"sockets\":[{\"role\":\"a\\u001b[2J\",\"path\":\"/run/x\"}],",
                        "\"sockets\":[{\"role\":\"Upper\",\"path\":\"/run/x\"}],",
                        "\"sockets\":[{\"role\":\"a".concat("b".repeat(40))
                                + "\",\"path\":\"/run/x\"}],",
                        "\"sockets\":[{\"role\":\"a\",\"path\":\"/run/x\"},"
                                + "{\"role\":\"a\",\"path\":\"/run/y\"}],",
                        "\"sockets\":[\"/run/x\"],",
                        "\"keeps\":[],",
                        "\"keeps\":{\"backup\":\"backup\"},",
                        "\"keeps\":{\"backup\":[]},",
                        "\"keeps\":{\"backup\":[1]},")) {
            assertThatThrownBy(
                            () -> TransportDescription.read(ADAPTER, described("[\"send\"]", own)))
                    .as(own)
                    .isInstanceOf(AdapterRefused.class)
                    .hasMessageContaining("misshapen");
        }
    }

    // Harm: a member of a wrong type was passed over or made text, so a transport was used with a
    // claim it did not make.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "\"attests\":\"zz-1\"|attests",
                "\"lifecycle\":[\"setup\",7711]|lifecycle",
                "\"takes\":{\"zz-1\":1}|takes",
                "\"waitsOn\":7711|waitsOn",
                "\"confirms\":7711|confirms",
                "\"persons\":\"zz-1\"|persons",
                "\"credentials\":\"zz-1\"|credentials",
                "\"credentials\":[{\"name\":\"PORELO_X\",\"lent\":\"zz-1\"}]|credentials[0].lent",
                "\"credentials\":[{\"name\":\"PORELO_X\",\"lent\":[\"setup\",7711]}]|credentials[0].lent"
            })
    void aMemberOfAWrongTypeRefusesTheDescribeByItsName(final String own, final String member) {
        assertThatThrownBy(
                        () ->
                                TransportDescription.read(
                                        ADAPTER, described("[\"send\",\"setup\"]", own + ",")))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.DESCRIBE_MALFORMED))
                .hasMessageContaining("The transport " + ADAPTER + " gives a misshapen " + member)
                .hasMessageNotContainingAny("zz-1", "7711");
    }

    @Test
    void aCredentialWithoutLentOrWithNoVariablesNameLendsNothing() {
        final TransportDescription read =
                TransportDescription.read(
                        ADAPTER,
                        described(
                                "[\"send\"]",
                                "\"credentials\":[{\"name\":\"PORELO_X\"},"
                                        + "{\"name\":\"no variable\",\"lent\":[\"setup\"]}],"));

        assertThat(read.lent()).as("nothing is lent, and the describe is taken").isEmpty();
    }

    @Test
    void aRefusalIsShownPrintableAndBoundedWhateverTheProgramCalledItself() {
        // Harm: a program's own words steer the terminal showing the refusal, or fill the log.
        final AdapterRefused refused =
                new AdapterRefused(
                        AdapterRefused.Reason.DESCRIBE_MALFORMED,
                        "calls itself \u001b]0;pwned\u0007" + "x".repeat(5000));

        final String shown = TransportDescription.shown(refused);

        assertThat(shown).doesNotContain("\u001b").doesNotContain("\u0007").hasSizeLessThan(600);
    }
}
