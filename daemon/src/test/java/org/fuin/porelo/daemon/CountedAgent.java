package org.fuin.porelo.daemon;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.agent.api.Finder;
import org.fuin.porelo.agent.api.Finding;
import org.fuin.porelo.app.base.PoreloContext;

/**
 * A test agent whose program writes one line per start into a file beside its definition: {@code
 * describe} when it is asked what it describes, {@code serve} when it is started and handshaken.
 *
 * <p>What it finds of itself is the first word of a file beside its definition: {@code SIGNED_IN}
 * or {@code NOT_SIGNED_IN}; without the file, nothing signed in. A file {@code .refuse} beside its
 * definition makes its start fail, {@code .serve-as} names it otherwise in its handshake, {@code
 * .gate} holds its start until a {@code .go} is there, and {@code .hang-once} makes its next
 * describe hang.
 */
public final class CountedAgent {

    private CountedAgent() {}

    /**
     * Serves the agent.
     *
     * @param args Definition file, the limits option and its line, serve verb and socket path.
     * @throws IOException If a file cannot be read.
     */
    public static void main(final String[] args) throws IOException, InterruptedException {
        if ("describe".equals(args[args.length - 1])) {
            System.out.println(
                    org.fuin.porelo.contracts.base.Json.write(
                            TestAgent.of(read(args[0], Files.readString(Path.of(args[0]))))
                                    .describe()
                                    .asMap()));
            return;
        }
        if (Files.exists(Path.of(args[0] + ".refuse"))) {
            // Describes itself, and will not start.
            System.exit(3);
        }
        // Says another name in its handshake than its directory's.
        final Path serveAs = Path.of(args[0] + ".serve-as");
        final String text = Files.readString(Path.of(args[0]));
        final AgentDefinition definition =
                read(
                        args[0],
                        Files.exists(serveAs)
                                ? text.replaceFirst(
                                        "(?m)^name: .*$", "name: " + Files.readString(serveAs))
                                : text);
        // Holds its start until the test lets it go, so a test can act while a scan runs.
        if (Files.exists(Path.of(args[0] + ".gate"))) {
            while (!Files.exists(Path.of(args[0] + ".go"))) {
                Thread.sleep(20);
            }
        }
        final Path finds = Path.of(args[0] + ".finds");
        try (AgentServer server =
                new AgentServer(
                        new TestAgent() {
                            @Override
                            public AgentDefinition definition() {
                                return definition;
                            }

                            @Override
                            public Finder finder() {
                                return directory -> {
                                    final boolean in =
                                            Files.exists(finds)
                                                    && Files.readString(finds)
                                                            .strip()
                                                            .equals("SIGNED_IN");
                                    return List.of(
                                            new Finding(
                                                    Finding.What.SIGN_IN,
                                                    directory.resolve("sign-in").toString(),
                                                    in
                                                            ? Finding.SignedIn.SIGNED_IN
                                                            : Finding.SignedIn.NOT_SIGNED_IN,
                                                    in ? Boolean.TRUE : null,
                                                    in ? "alpha" : null,
                                                    in ? Finding.Kind.API_KEY : null));
                                };
                            }
                        },
                        Path.of(args[args.length - 1]))) {
            System.out.println("ready " + args[args.length - 1]);
            System.out.flush();
            server.serve();
        }
    }

    private static AgentDefinition read(final String file, final String text) {
        return AgentDefinitionReader.read(new StringReader(text), file);
    }

    /**
     * Installs the agent and the provider alpha it can drive, in the account's adapters.
     *
     * @param context The machine.
     * @param name The agent's name.
     * @param configDirectory Whether it declares a directory of its own, so that it is asked what
     *     it finds there.
     * @return Its program.
     * @throws IOException If a file cannot be written.
     */
    public static Path installed(
            final PoreloContext context, final String name, final boolean configDirectory)
            throws IOException {
        return installed(
                context, context.paths().xdg().data().resolve("adapters"), name, configDirectory);
    }

    /**
     * Installs the agent and the provider alpha it can drive, in an adapters directory.
     *
     * @param context The machine.
     * @param root The adapters directory.
     * @param name The agent's name.
     * @param configDirectory Whether it declares a directory of its own.
     * @return Its program.
     * @throws IOException If a file cannot be written.
     */
    public static Path installed(
            final PoreloContext context,
            final Path root,
            final String name,
            final boolean configDirectory)
            throws IOException {
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("alpha.yaml"),
                """
                name: alpha
                upstream: https://alpha.example.com
                dialects: { spoken: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """);
        final Path agents = Files.createDirectories(root);
        final Path definition = agents.resolve(name + ".yaml");
        Files.writeString(
                definition,
                """
                name: %s
                binary: %s-cli
                %sgit_identity: { name: Counted, email: counted@example.com }
                headless: { prompt_flag: "-p" }
                allowed_domains: [agent.example.com]
                provider:
                  dialect: spoken
                  default: alpha
                  endpoint: url
                  base_url_env: COUNTED_BASE_URL
                  token_env: { _default: COUNTED_KEY }
                """
                        .formatted(
                                name,
                                name,
                                configDirectory ? "config_dir: \"~/." + name + "\"\n" : ""));
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, name);
        Files.writeString(executable, program(definition, "a"));
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    /**
     * Returns the program of an agent, which writes its line and starts the agent.
     *
     * @param definition The agent's definition.
     * @param padding Written into a comment, so a program of another length can be made.
     * @return The program's text.
     */
    public static String program(final Path definition, final String padding) {
        return "#!/bin/sh\n# "
                + padding
                + "\ncase \"$*\" in *describe) echo describe ;; *) echo serve ;; esac >> '"
                + starts(definition)
                // A describe that hangs once, past the directory's wait.
                + "'\ncase \"$*\" in *describe) if [ -e '"
                + definition
                + ".hang-once' ]; then rm -f '"
                + definition
                + ".hang-once'; sleep 15; fi ;; esac"
                + "\nexec '"
                + Path.of(System.getProperty("java.home"), "bin", "java")
                + "' -Xmx256m -cp '"
                + System.getProperty("java.class.path")
                + "' '"
                + CountedAgent.class.getName()
                + "' '"
                + definition
                + "' \"$@\"\n";
    }

    /**
     * Returns the file an agent's program writes its starts into.
     *
     * @param definition The agent's definition.
     * @return The file.
     */
    public static Path starts(final Path definition) {
        return Path.of(definition + ".starts");
    }

    /**
     * Counts the lines of one kind an agent's program wrote.
     *
     * @param context The machine.
     * @param name The agent's name.
     * @param kind {@code describe} or {@code serve}.
     * @return How many.
     * @throws IOException If the file cannot be read.
     */
    public static long count(final PoreloContext context, final String name, final String kind)
            throws IOException {
        return count(context.paths().xdg().data().resolve("adapters"), name, kind);
    }

    /**
     * Counts the lines of one kind an agent's program in an adapters directory wrote.
     *
     * @param root The adapters directory.
     * @param name The agent's name.
     * @param kind {@code describe} or {@code serve}.
     * @return How many.
     * @throws IOException If the file cannot be read.
     */
    public static long count(final Path root, final String name, final String kind)
            throws IOException {
        final Path file = starts(root.resolve(name + ".yaml"));
        return Files.exists(file)
                ? Files.readAllLines(file).stream().filter(kind::equals).count()
                : 0;
    }
}
