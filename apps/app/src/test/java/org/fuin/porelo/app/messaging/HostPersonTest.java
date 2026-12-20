package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.HostForgeLending;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link HostPerson}: a task's start and end told to the host, by its contract. */
class HostPersonTest {

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aMachineRecordedAsHostRequiresTheHelperEvenWhenItIsMissing() throws Exception {
        final PoreloContext context = context();
        final HostPerson host = HostKinds.recorded(context, "host");

        assertThat(context.paths().hostProgram())
                .as("the record alone identifies a host whose helper is missing")
                .doesNotExist();
        assertThat(host.present()).isTrue();
        assertThatThrownBy(() -> host.start("fix", "certificate", null))
                .as("a host must refuse when its helper is missing")
                .isInstanceOf(HostPerson.Refused.class)
                .hasMessageContaining("install the porelo-host package");
    }

    @Test
    void theHelperAndTheHostDirectoryOfALocalInstallationMakeNoHost() throws Exception {
        final PoreloContext context = context();
        final Path helper = context.paths().hostProgram();
        Files.createDirectories(helper.getParent());
        Files.writeString(helper, "#!/bin/sh\n");
        final HostPerson host = HostKinds.recorded(context, "local");

        assertThat(host.present()).isFalse();
        assertThat(host.show("SHA256:" + "A".repeat(43)))
                .as("no host is asked for a task record")
                .isNull();
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void theHelperAloneMakesNoHost() throws Exception {
        final Path helper = dir.resolve("porelo-host");
        Files.writeString(helper, "#!/bin/sh\n");
        helper.toFile().setExecutable(true);
        assertThat(new HostPerson(context(), helper, dir.resolve("absent-host")).present())
                .as("the minimal installation, whatever program lies at the helper's path")
                .isFalse();
    }

    @Test
    void aHelperOnlyRootMayRunServesAHost() throws Exception {
        final PoreloContext context = context();
        HostKinds.record(context.paths().hostDirectory(), "host");
        final Path helper = dir.resolve("porelo-host");
        Files.writeString(helper, "#!/bin/sh\n");
        helper.toFile().setExecutable(false);
        assertThat(HostKinds.reading(context, helper).present()).isTrue();
    }

    @Test
    void aHostDirectoryWithoutItsRecordIsNoHost() throws Exception {
        // As the host installation leaves it after its down or during its up.
        final PoreloContext context = context();
        Files.createDirectories(context.paths().hostDirectory());
        final HostPerson host = HostKinds.reading(context, dir.resolve("helper"));

        assertThat(host.present()).isFalse();
        assertThat(host.show("SHA256:" + "A".repeat(43)))
                .as("no host is asked for a task record")
                .isNull();
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aRecordNamingAnUnknownKindIsRefusedNeverAnsweredEitherWay() throws Exception {
        final PoreloContext context = context();
        HostKinds.record(context.paths().hostDirectory(), "server");
        final HostPerson host = HostKinds.reading(context, dir.resolve("helper"));

        assertThatThrownBy(host::present)
                .isInstanceOfSatisfying(
                        HostPerson.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(HostPerson.KIND_UNREAD);
                            assertThat(ex.getMessage())
                                    .startsWith("whether this machine is a host cannot be said")
                                    .contains(
                                            context.paths().hostDirectory().resolve("host.yml")
                                                    + ": installation server is neither local"
                                                    + " nor host");
                        });
        assertThatThrownBy(() -> host.show("SHA256:" + "A".repeat(43)))
                .as("a task record is not taken for absent")
                .isInstanceOf(HostPerson.Refused.class);
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aRecordNotRootsIsRefusedNeverAnsweredEitherWay() throws Exception {
        // The test's own directory: with this machine's ownership check the record is not root's.
        final PoreloContext context = context();
        HostKinds.record(context.paths().hostDirectory(), "host");
        assertThatThrownBy(() -> new HostPerson(context).present())
                .isInstanceOfSatisfying(
                        HostPerson.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(HostPerson.KIND_UNREAD);
                            assertThat(ex.getMessage()).contains("host.yml cannot be read");
                        });
    }

    @Test
    void theStartHandsTheCertificateOnItsInputAndTakesTheTokenFromItsOutput() {
        runner.answering("task start fix", "forge-token-value");
        final HostPerson host =
                new HostPerson(context(), dir.resolve("helper"), dir.resolve("absent-host"));

        assertThat(host.start("fix", "ssh-ed25519-cert-v01@openssh.com AAAA", null))
                .isEqualTo("forge-token-value");
        final var call = runner.invocations().getLast();
        assertThat(call.arguments())
                .containsExactly(
                        HostForgeLending.SUDO.toString(),
                        "-n",
                        dir.resolve("helper").toString(),
                        "task",
                        "start",
                        "fix");
        assertThat(call.input()).isEqualTo("ssh-ed25519-cert-v01@openssh.com AAAA\n");
        assertThat(call.describe()).doesNotContain("AAAA");
    }

    @Test
    void aStartThatGoesOnInAPullRequestNamesItsBranch() {
        // Harm: the host judges the task's push as one to a branch it has no business on.
        final HostPerson host =
                new HostPerson(context(), dir.resolve("helper"), dir.resolve("absent-host"));

        host.start("fix", "cert", "porelo/old");
        assertThat(runner.invocations().getLast().arguments())
                .endsWith("task", "start", "--goes-on-in", "porelo/old", "fix");
        host.startUncertified("fix", "porelo/old");
        assertThat(runner.invocations().getLast().arguments())
                .endsWith("task", "start", "--goes-on-in", "porelo/old", "fix");
    }

    @Test
    void theEndNamesTheProjectBeforeTheTask() {
        // The host keeps a task by project and name: another project's task of the name is not it.
        runner.answering("task end acme fix", "{\"task\":\"fix\",\"ended\":true}\n");
        final HostPerson host =
                new HostPerson(context(), dir.resolve("helper"), dir.resolve("absent-host"));

        assertThat(host.end("acme", "fix")).isTrue();
        assertThat(runner.invocations().getLast().arguments())
                .containsExactly(
                        HostForgeLending.SUDO.toString(),
                        "-n",
                        dir.resolve("helper").toString(),
                        "task",
                        "end",
                        "acme",
                        "fix");
    }

    @Test
    void oneLineEndAfterTheTokenIsNoPartOfIt() {
        // A token kept with its line end fails at the forge, so the task's every push would.
        runner.answering("task start fix", "forge-token-value\n");
        final HostPerson host =
                new HostPerson(context(), dir.resolve("helper"), dir.resolve("absent-host"));

        assertThat(host.start("fix", "cert", null)).isEqualTo("forge-token-value");
        runner.answering("task start fix", "");
        assertThat(host.start("fix", "cert", null)).as("a host without a forge").isEmpty();
    }

    @Test
    void aRefusalSaysWhyAndAnEndIsCheckedByItsAnswer() {
        runner.failing(
                "task start fix", 65, "the certificate is not signed by alice's current key\n");
        final HostPerson host =
                new HostPerson(context(), dir.resolve("helper"), dir.resolve("absent-host"));
        assertThatThrownBy(() -> host.start("fix", "cert", null))
                .isInstanceOf(HostPerson.Refused.class)
                .hasMessageContaining("not signed by alice's current key")
                .satisfies(ex -> assertThat(((HostPerson.Refused) ex).code()).isEqualTo(65));

        runner.answering("task end acme fix", "{\"task\":\"fix\",\"ended\":true}\n");
        assertThat(host.end("acme", "fix")).isTrue();
        runner.answering("task end acme other", "{\"task\":\"fix\",\"ended\":true}\n");
        assertThat(host.end("acme", "other")).as("an answer about another task").isFalse();
        runner.answering("task end acme empty", "");
        assertThat(host.end("acme", "empty"))
                .as("no answer at all, which ends no removal")
                .isFalse();
        runner.answering("task end acme broken", "{\"task\":");
        assertThat(host.end("acme", "broken")).as("an answer that does not read").isFalse();
    }

    @Test
    void everyCallOfTheHostIsGivenNoneOfTheSessionsEnvironment() throws Exception {
        // A desktop session's bus address, passed on, is refused by the host program.
        runner.answering("task start fix", "token");
        runner.answering("task end acme fix", "{\"task\":\"fix\",\"ended\":true}\n");
        runner.answering("task show", "");
        final PoreloContext context = context();
        HostKinds.record(context.paths().hostDirectory(), "host");
        final HostPerson host = HostKinds.reading(context, dir.resolve("helper"));

        host.start("fix", "cert", null);
        host.end("acme", "fix");
        host.show("SHA256:" + "A".repeat(43));

        assertThat(runner.invocations())
                .hasSize(3)
                .allSatisfy(
                        call -> {
                            assertThat(call.inheritsEnvironment()).isFalse();
                            assertThat(call.workingDirectory()).isEqualTo(Path.of("/"));
                            assertThat(call.environment())
                                    .isEqualTo(HostForgeLending.HOST_ENVIRONMENT)
                                    .doesNotContainKey("DBUS_SESSION_BUS_ADDRESS");
                        });
    }

    @org.junit.jupiter.api.BeforeEach
    void installedHelper() throws Exception {
        Files.writeString(dir.resolve("helper"), "fixture");
    }

    @Test
    void aMissingHostToolRefusesWithoutRunningAnOldScript() {
        final HostPerson host =
                new HostPerson(context(), dir.resolve("absent"), dir.resolve("absent-host"));
        assertThatThrownBy(() -> host.start("fix", "cert", null))
                .isInstanceOfSatisfying(
                        HostPerson.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(69);
                            assertThat(ex.getMessage())
                                    .contains("/usr/sbin/porelo-host", "install");
                        });
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aConfiguredHostWithoutTheToolStillAttemptsNoOldScript() throws Exception {
        final PoreloContext context = context();
        HostKinds.record(context.paths().hostDirectory(), "host");
        final HostPerson host = HostKinds.reading(context, dir.resolve("missing"));
        assertThat(host.present()).isTrue();
        assertThatThrownBy(() -> host.end("acme", "fix"))
                .isInstanceOf(HostPerson.Refused.class)
                .hasMessageContaining("/usr/sbin/porelo-host");
        assertThatThrownBy(() -> host.show("SHA256:" + "A".repeat(43)))
                .isInstanceOf(HostPerson.Refused.class)
                .hasMessageContaining("/usr/sbin/porelo-host");
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aMachineWithoutAHostNeverAsksSudoForATaskRecord() {
        final HostPerson host =
                new HostPerson(context(), dir.resolve("absent"), dir.resolve("absent-host"));
        assertThat(host.show("SHA256:" + "A".repeat(43))).isNull();
        assertThat(runner.invocations()).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {64, 65, 69, 73, 77, 78})
    void theHostWrappersRefusalKeepsTheHelpersCode(int code) {
        runner.failing("task start fix", code, "safe refusal");
        final HostPerson host =
                new HostPerson(context(), dir.resolve("helper"), dir.resolve("absent-host"));
        assertThatThrownBy(() -> host.start("fix", "certificate", null))
                .isInstanceOfSatisfying(
                        HostPerson.Refused.class,
                        refusal -> assertThat(refusal.code()).isEqualTo(code));
    }

    @Test
    void theSwitchesAreWhatTheHostNamesAndNoneWhereItCannotSay() throws Exception {
        final Path helper = Files.writeString(dir.resolve("helper"), "#!/bin/sh\n");
        final HostPerson host = new HostPerson(context(), helper, dir.resolve("absent-host"));

        runner.answering("test-switches --json", "{\"switches\":[\"start-uncertified\"]}\n");
        assertThat(host.switches()).containsExactly(HostPerson.START_UNCERTIFIED);
        assertThat(runner.invocations().getLast().arguments())
                .containsExactly(
                        HostForgeLending.SUDO.toString(),
                        "-n",
                        helper.toString(),
                        "test-switches",
                        "--json");
        for (String answer :
                java.util.List.of(
                        "{\"switches\":[]}",
                        "",
                        "{\"switches\":\"start-uncertified\"}",
                        "{\"switches\":[\"start-uncertified\",1]}",
                        "[\"start-uncertified\"]",
                        "{\"switches\":")) {
            runner.answering("test-switches --json", answer);
            assertThat(host.switches()).as(answer).isEmpty();
        }
        runner.failing("test-switches --json", 64, "Unmatched argument\n");
        assertThat(host.switches()).as("a helper that does not know the verb").isEmpty();
        runner.timingOut("test-switches --json");
        assertThat(host.switches()).as("a helper that cannot be run").isEmpty();
        assertThat(
                        new HostPerson(context(), dir.resolve("absent"), dir.resolve("absent-host"))
                                .switches())
                .as("no helper")
                .isEmpty();
    }

    @Test
    void anUncertifiedStartGivesTheHostAnEmptyInput() throws Exception {
        final Path helper = Files.writeString(dir.resolve("helper"), "#!/bin/sh\n");
        runner.answering("task start fix", "forge-token-value\n");
        final HostPerson host = new HostPerson(context(), helper, dir.resolve("absent-host"));

        assertThat(host.startUncertified("fix", null)).isEqualTo("forge-token-value");
        final var call = runner.invocations().getLast();
        assertThat(call.arguments())
                .containsExactly(
                        HostForgeLending.SUDO.toString(),
                        "-n",
                        helper.toString(),
                        "task",
                        "start",
                        "fix");
        assertThat(call.input()).isEmpty();

        runner.failing("task start other", 65, "this host is not in test mode\n");
        assertThatThrownBy(() -> host.startUncertified("other", null))
                .isInstanceOf(HostPerson.Refused.class)
                .satisfies(ex -> assertThat(((HostPerson.Refused) ex).code()).isEqualTo(65));
    }

    private PoreloContext context() {
        return new PoreloContext(
                runner,
                new PoreloPaths(XdgPaths.of(name -> null, dir.resolve("home")), dir.resolve("bin")),
                args -> 0);
    }
}
