package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.machines.Ssh;

/**
 * Steps for an MCP server outside of Porelo: they start a stand-in, give it its tools and read
 * which requests reached it.
 */
public final class McpServerSteps {

    private final StubMcpServer servers;

    /**
     * Creates the steps over the scenario's world.
     *
     * @param world The scenario's world.
     */
    public McpServerSteps(World world) {
        this(
                new ForgeStub.Script() {
                    @Override
                    public Ssh.Output run(String command) throws IOException {
                        return world.run(command);
                    }

                    @Override
                    public Ssh.Output run(String command, String stdin) throws IOException {
                        return world.run(command, stdin);
                    }
                });
    }

    /** As the public one, with what runs a command. */
    McpServerSteps(ForgeStub.Script script) {
        this.servers = new StubMcpServer(script);
    }

    /**
     * Starts a server that wants a key.
     *
     * @param name The server's name.
     * @param revision The revision of the protocol it speaks.
     * @param tools The names of its tools, separated by commas.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a stand-in MCP server {string} of revision {string} with the tools {string}")
    public void aServer(String name, String revision, String tools) throws IOException {
        servers.serve(name, revision, true, names(tools));
    }

    /**
     * Starts a server that takes no key.
     *
     * @param name The server's name.
     * @param revision The revision of the protocol it speaks.
     * @param tools The names of its tools, separated by commas.
     * @throws IOException If the machine cannot be reached.
     */
    @Given(
            "a stand-in MCP server {string} of revision {string} without a key and with the tools {string}")
    public void aServerWithoutAKey(String name, String revision, String tools) throws IOException {
        servers.serve(name, revision, false, names(tools));
    }

    /**
     * Gives a server other tools while it runs.
     *
     * @param name The server.
     * @param tools A JSON array of tools, each with name, description and inputSchema.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stand-in MCP server {string} offers these tools:")
    public void offers(String name, String tools) throws IOException {
        if (!(Json.parse(tools) instanceof List<?> list)) {
            throw new AssertionError("the tools are no JSON array");
        }
        servers.change(name, "tools", list);
    }

    /**
     * Has a server give its list of tools in pages.
     *
     * @param name The server.
     * @param size How many tools one page holds.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stand-in MCP server {string} lists its tools in pages of {int}")
    public void inPages(String name, int size) throws IOException {
        servers.change(name, "page", size);
    }

    /**
     * Has a server answer with server-sent events, each message over several data lines.
     *
     * @param name The server.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stand-in MCP server {string} answers with events")
    public void withEvents(String name) throws IOException {
        servers.change(name, "events", true);
    }

    /**
     * Asserts how often a message reached a server.
     *
     * @param name The server.
     * @param message A method, such as {@code tools/list}, or a call and its tool, such as {@code
     *     tools/call read_a}.
     * @param times How often.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the stand-in MCP server {string} received {string} {int} time(s)")
    public void received(String name, String message, int times) throws IOException {
        final List<StubMcpServer.Request> requests = of(name);
        assertThat(
                        requests.stream()
                                .flatMap(request -> request.said().stream())
                                .filter(said -> said.equals(message) || method(said, message))
                                .count())
                .as("how often %s reached %s, of %s", message, name, requests)
                .isEqualTo(times);
    }

    /**
     * Asserts that every request at a server carried its key, and that there was one.
     *
     * @param name The server.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("every request at the stand-in MCP server {string} carried its key")
    public void carriedItsKey(String name) throws IOException {
        carried(name, "right");
    }

    /**
     * Asserts that no request at a server carried a key, and that there was one.
     *
     * @param name The server.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("no request at the stand-in MCP server {string} carried a key")
    public void carriedNoKey(String name) throws IOException {
        carried(name, "none");
    }

    /**
     * Asserts that nothing was asked of the stand-in but its servers' own addresses.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the stand-in MCP servers received no request at another address")
    public void noOtherAddress() throws IOException {
        assertThat(servers.requests())
                .as("the requests at an address no server has")
                .noneMatch(request -> request.server() == null);
    }

    /**
     * Stops the servers the scenario started, passed or failed.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After
    public void stop() throws IOException {
        if (servers.running()) {
            servers.stop();
        }
    }

    private void carried(String name, String key) throws IOException {
        assertThat(of(name))
                .as("the requests at %s, each with the key it carried", name)
                .isNotEmpty()
                .allMatch(request -> request.key().equals(key));
    }

    private List<StubMcpServer.Request> of(String name) throws IOException {
        return servers.requests().stream()
                .filter(request -> Objects.equals(name, request.server()))
                .toList();
    }

    /** Whether a call is one of the method asked for without a tool. */
    private static boolean method(String said, String asked) {
        return !asked.contains(" ") && said.startsWith(asked + " ");
    }

    private static List<String> names(String tools) {
        return Stream.of(tools.split(",")).map(String::strip).toList();
    }
}
