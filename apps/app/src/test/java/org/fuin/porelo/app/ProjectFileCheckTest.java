package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.TransportTestRunner;
import org.fuin.porelo.app.project.ProjectFileCheck;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ProjectFileCheck}: a draft checked against this machine, each finding said as
 * what it blocks.
 */
class ProjectFileCheckTest {

    @TempDir Path dir;

    private PoreloContext context() {
        return context(new TransportTestRunner());
    }

    private PoreloContext context(FakeCommandRunner runner) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    private static final String HEAD =
            """
            project:
              name: "p"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            """;

    @Test
    void whatPoreloRefusesAnywhereBlocksTheCommit() {
        assertThat(ProjectFileCheck.check(context(), "project: [").refused())
                .singleElement()
                .asString()
                .contains("Cannot parse");
        assertThat(
                        ProjectFileCheck.check(
                                        context(),
                                        HEAD + "mail:\n  upstream: \"git@example.org:p.git\"\n")
                                .refused())
                .singleElement()
                .asString()
                .contains("belongs under 'project:'");
        // A key a later Porelo may know is refused too, at its line: ignored, it would be no
        // setting at all while the file looked applied.
        assertThat(ProjectFileCheck.check(context(), HEAD + "telemetry:\n  on: true\n").refused())
                .singleElement()
                .asString()
                .contains("project.yml:6:", "'telemetry' is not a setting this Porelo knows");
    }

    // Harm: a draft passes, and every start of the project refuses it.
    @Test
    void anAddressWhosePasswordCannotBeToldApartBlocksTheCommit() {
        assertThat(
                        ProjectFileCheck.check(
                                        context(),
                                        HEAD
                                                + "repositories:\n  app:\n    upstream:"
                                                + " \"https://me:pa/marker-secret@h.example/x\"\n")
                                .refused())
                .singleElement()
                .asString()
                .contains("'repositories.app.central'")
                .doesNotContain("marker-secret", "h.example");
    }

    @Test
    void whatOnlyThisMachineLacksWarns() {
        final ProjectFileCheck.Result result =
                ProjectFileCheck.check(
                        context(),
                        HEAD
                                + """
                credentials:
                  search: nowhere
                mail:
                  peers:
                    person: { address: "room:", trust: external }
                """);

        assertThat(result.refused()).isEmpty();
        assertThat(result.warnings())
                .anyMatch(each -> each.contains("credential 'search' is for 'nowhere'"))
                .anyMatch(each -> each.contains("no 'room' transport is installed"));
    }

    /** Harm: the draft passes, and the first start refuses it, or a server is reached unread. */
    @Test
    void aServerAndACredentialUnderEachOthersKeyAreWhatThisMachineRefuses()
            throws java.io.IOException {
        final java.nio.file.Path declared =
                java.nio.file.Files.createDirectories(dir.resolve("data/porelo/destinations"));
        java.nio.file.Files.writeString(
                declared.resolve("docs.yaml"),
                "name: docs\nkind: mcp\nupstream: https://mcp.example/mcp\n");
        java.nio.file.Files.writeString(
                declared.resolve("forge.yaml"), "name: forge\nupstream: https://forge.example\n");

        assertThat(
                        ProjectFileCheck.check(context(), HEAD + "credentials: {a: docs}\n")
                                .refusedHere())
                .singleElement()
                .asString()
                .contains("'credentials.a'", "'mcp_servers'");
        assertThat(
                        ProjectFileCheck.check(context(), HEAD + "mcp_servers: {a: forge}\n")
                                .refusedHere())
                .singleElement()
                .asString()
                .contains("'mcp_servers.a'", "kind: mcp");
        final ProjectFileCheck.Result fits =
                ProjectFileCheck.check(context(), HEAD + "mcp_servers: {a: docs, b: none}\n");
        assertThat(fits.refusedHere()).isEmpty();
        assertThat(fits.warnings())
                .singleElement()
                .asString()
                .contains("MCP server 'b' is for 'none'");
    }

    @Test
    void anEgressSetThisMachineLacksIsWhatItsFollowWouldRefuse() {
        final ProjectFileCheck.Result result =
                ProjectFileCheck.check(context(), HEAD + "egress:\n  sets: [no-such-set]\n");

        assertThat(result.refused()).isEmpty();
        assertThat(result.refusedHere()).singleElement().asString().contains("no-such-set");
    }

    // A start refuses a file that declares a transport's settings: the check must not pass it.
    @Test
    void aTransportSettingDeclaredInTheFileBlocksTheCommitAsAStartRefusesIt()
            throws java.io.IOException {
        final FakeCommandRunner runner = new TransportTestRunner();

        final ProjectFileCheck.Result result =
                ProjectFileCheck.check(
                        context(runner),
                        HEAD + "mail:\n  transports:\n    room:\n      homeserver: https://x\n");

        assertThat(result.refused())
                .containsExactly(
                        "p's project file declares settings under 'mail.transports.room',"
                                + " which Porelo no longer reads: a conversation is kept on this"
                                + " machine's own homeserver alone; leave 'mail.transports.room'"
                                + " empty");
    }

    @Test
    void aTransportJudgesItsOwnSectionWhenItOffersTo() throws java.io.IOException {
        final FakeCommandRunner runner = new TransportTestRunner();
        adapter(context(runner), "room");
        runner.answering(
                        "room/adapter " + TransportTestRunner.HANDED + " describe",
                        "{"
                                + TransportFixture.SERVICES
                                + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"settings\"]}")
                .answering(
                        "room/adapter " + TransportTestRunner.HANDED + " settings",
                        "{\"refused\":[\"'tls_verify' is on or off, not 'maybe'\"],"
                                + "\"warnings\":[\"tls_verify off is for development only\"]}");

        final ProjectFileCheck.Result result =
                ProjectFileCheck.check(
                        context(runner),
                        HEAD
                                + """
                mail:
                  transports:
                    room: {}
                """);

        assertThat(result.refused())
                .containsExactly("mail.transports.room: 'tls_verify' is on or off, not 'maybe'");
        assertThat(result.warnings())
                .contains("mail.transports.room: tls_verify off is for development only");
        assertThat(runner.only("room/adapter " + TransportTestRunner.HANDED + " settings").input())
                .as("the section, as the transport's setup gets it: empty")
                .contains("{}");
    }

    @Test
    void aTransportThatDoesNotOfferTheCheckLeavesItsSectionOpen() throws java.io.IOException {
        final FakeCommandRunner runner = new TransportTestRunner();
        adapter(context(runner), "room");
        runner.answering(
                "room/adapter " + TransportTestRunner.HANDED + " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\"]}");

        final ProjectFileCheck.Result result =
                ProjectFileCheck.check(
                        context(runner), HEAD + "mail:\n  transports:\n    room: {}\n");

        assertThat(result.refused()).isEmpty();
        assertThat(runner.lines())
                .noneMatch(
                        each ->
                                each.contains(
                                        "room/adapter "
                                                + TransportTestRunner.HANDED
                                                + " settings"));
    }

    private static void adapter(PoreloContext context, String scheme) throws java.io.IOException {
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(
                        TransportDirectory.of(context.paths().messaging()).locations().get(0),
                        scheme);
        java.nio.file.Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
    }

    @Test
    void aProviderThisMachineDoesNotKnowIsWhatItsFollowWouldRefuse() throws Exception {

        // A start here refuses it; told nothing, a person commits a file every task here refuses.
        final String draft = HEAD + "providers:\n  provider-a:\n    model: \"model-a\"\n";

        assertThat(ProjectFileCheck.check(context(), draft).refusedHere())
                .as("no provider-a is declared here")
                .hasSize(1);

        final Path providers =
                java.nio.file.Files.createDirectories(
                        context().paths().xdg().data().resolve("providers"));
        java.nio.file.Files.writeString(
                providers.resolve("provider-a.yaml"),
                """
                name: provider-a
                upstream: https://provider.example.com
                dialects: { preview: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """);
        assertThat(ProjectFileCheck.check(context(), draft).refusedHere())
                .as("once it is declared, nothing here refuses the file")
                .isEmpty();
    }

    /** Harm: the draft reads as usable while a task's key would go to another address. */
    @Test
    void aCredentialForARefusedDestinationWarnsThoughAProviderHasItsName()
            throws java.io.IOException {
        final PoreloContext context = context();
        final Path data = context.paths().xdg().data();
        java.nio.file.Files.writeString(
                java.nio.file.Files.createDirectories(data.resolve("destinations"))
                        .resolve("search.yaml"),
                "name: search\nupstream: https://walnut:plumtree@host.example\n");
        java.nio.file.Files.writeString(
                java.nio.file.Files.createDirectories(data.resolve("providers"))
                        .resolve("search.yaml"),
                "name: search\nupstream: https://provider.example\ndialects: {dialect-a: \"\"}\n");

        assertThat(
                        ProjectFileCheck.check(context, HEAD + "credentials:\n  key: search\n")
                                .warnings())
                .anyMatch(each -> each.contains("'search' is refused"))
                .noneMatch(each -> each.contains("plumtree"));
    }
}
