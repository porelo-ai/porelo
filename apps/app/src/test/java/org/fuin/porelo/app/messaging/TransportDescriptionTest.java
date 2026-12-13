package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.junit.jupiter.api.Test;

/** A transport is read from its describe, and one Porelo does not understand is refused by name. */
class TransportDescriptionTest {

    private static final Path ADAPTER = Path.of("/usr/libexec/porelo/adapters/room/adapter");

    private static String described(final String functions, final String own) {
        return "{\"adapter\":\"room\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\","
                + "\"version\":1,\"functions\":"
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
                                                .replace("\"version\":1", "\"version\":2")))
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
                                        described("[\"send\"]", "\"lifecycle\":[\"setup\"],")))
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
