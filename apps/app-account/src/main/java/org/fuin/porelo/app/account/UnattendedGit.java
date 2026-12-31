package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.BoundedCommand;

/** Keeps Git from starting credential dialogs or signing prompts when nobody can answer. */
public final class UnattendedGit {
    private UnattendedGit() {}

    /** Returns the variables that keep git from asking anybody. */
    public static Map<String, String> environment() {
        return Map.of(
                "GIT_TERMINAL_PROMPT",
                "0",
                "GIT_ASKPASS",
                "/bin/false",
                "SSH_ASKPASS_REQUIRE",
                "never");
    }

    /** An absent unattended signer, kept distinct from a failed Git operation. */
    public static final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unavailable() {
            super(
                    "there is no terminal to ask for signing; unattended signing needs an SSH key served by "
                            + "SSH_AUTH_SOCK; configure gpg.format=ssh and user.signingkey with its public key");
        }
    }

    /**
     * Returns what runs commands where nobody can answer git; the context's own runner where a
     * person can.
     *
     * @param context The machine.
     * @return The runner.
     */
    public static CommandRunner runner(AccountContext context) {
        if (context.input().canPrompt()) return context.runner();
        return given -> {
            final int at = gitIn(given);
            if (at < 0) return context.runner().run(given);
            // What holds git to its limit stays in front of the prepared one.
            final List<String> holding = given.arguments().subList(0, at);
            final Command command =
                    given.withArguments(given.arguments().subList(at, given.arguments().size()));
            final boolean signing =
                    command.arguments().contains("merge") && command.arguments().contains("-S");
            Command prepared = prepare(context, command, signing);
            if (signing) {
                final Signer signer = servedSigningKey(context, command);
                final List<String> arguments = new ArrayList<>(prepared.arguments());
                arguments.addAll(
                        arguments.indexOf("merge"),
                        List.of("-c", "user.signingkey=key::" + signer.key()));
                final Map<String, String> variables =
                        new java.util.LinkedHashMap<>(prepared.environment());
                variables.put("SSH_AUTH_SOCK", signer.socket());
                prepared = copy(prepared, arguments, variables);
            }
            final List<String> words = new ArrayList<>(holding);
            words.addAll(prepared.arguments());
            return context.runner().run(prepared.withArguments(words));
        };
    }

    /** Where a command names git, by itself or behind a limit; -1 when it runs another program. */
    private static int gitIn(Command command) {
        final int at = BoundedCommand.programIn(command.arguments());
        return command.arguments().get(at).equals("git") ? at : -1;
    }

    /** Reads the person's configuration where no repository adds its own. */
    public static OwnGit own(AccountContext context) {
        final Command git = Command.of("git", "-C", "/");
        String key = null;
        if (setting(context, git, git.arguments(), "gpg.format").equals("ssh")) {
            try {
                key =
                        publicKey(
                                context,
                                git,
                                setting(context, git, git.arguments(), "user.signingkey"));
            } catch (Unavailable
                    | CredentialException
                    | IOException
                    | java.nio.file.InvalidPathException ex) {
                // No key this can name: none of the agent's is marked as git's own.
            }
        }
        return new OwnGit(
                setting(context, git, git.arguments(), "user.name"),
                setting(context, git, git.arguments(), "user.email"),
                key);
    }

    private record Signer(String key, String socket) {}

    private static Signer servedSigningKey(AccountContext context, Command command) {
        final String socket = context.environment().apply("SSH_AUTH_SOCK");
        if (!configured(context, command, "gpg.format").equals("ssh")
                || socket == null
                || socket.isBlank()) {
            throw new Unavailable();
        }
        try {
            final String publicKey =
                    publicKey(context, command, configured(context, command, "user.signingkey"));
            final String served =
                    AgentPublicKeys.all(context.runner(), context.environment()).stream()
                            .map(AgentPublicKeys::validated)
                            .filter(
                                    key ->
                                            AgentPublicKeys.fingerprint(key)
                                                    .equals(AgentPublicKeys.fingerprint(publicKey)))
                            .findFirst()
                            .orElseThrow(Unavailable::new);
            return new Signer(served, socket);
        } catch (CredentialException
                | CommandException
                | IOException
                | java.nio.file.InvalidPathException ex) {
            throw new Unavailable();
        }
    }

    private static String publicKey(AccountContext context, Command command, String configured)
            throws IOException {
        if (configured.startsWith("key::"))
            return AgentPublicKeys.validated(configured.substring(5));
        if (configured.matches("(?:sk-)?(?:ssh|ecdsa)-\\S+\\s+.*"))
            return AgentPublicKeys.validated(configured);
        if (configured.isBlank()) throw new Unavailable();
        // Read only the public companion; the private file never reaches ssh-keygen.
        final String publicFile = configured.endsWith(".pub") ? configured : configured + ".pub";
        Path file =
                publicFile.startsWith("~/")
                        ? context.paths().xdg().home().resolve(publicFile.substring(2))
                        : Path.of(publicFile);
        if (!file.isAbsolute()) {
            final int directory = command.arguments().indexOf("-C");
            final Path base =
                    directory >= 0
                            ? Path.of(command.arguments().get(directory + 1))
                            : command.workingDirectory() != null
                                    ? command.workingDirectory()
                                    : Path.of("").toAbsolutePath();
            file = base.resolve(file);
        }
        if (!Files.isRegularFile(file) || Files.size(file) > 64 * 1024) throw new Unavailable();
        return AgentPublicKeys.validated(Files.readString(file).strip());
    }

    private static String configured(AccountContext context, Command command, String property) {
        // Ask in the merge's scratch repository, where includeIf may choose a different signer.
        return setting(
                context,
                command,
                command.arguments().subList(0, command.arguments().indexOf("merge")),
                property);
    }

    private static String setting(
            AccountContext context, Command command, List<String> before, String property) {
        final List<String> arguments = new ArrayList<>(before);
        arguments.addAll(List.of("config", "--get", property));
        final var configured =
                context.runner()
                        .run(
                                prepare(
                                        context,
                                        new Command(
                                                arguments,
                                                command.workingDirectory(),
                                                command.environment(),
                                                null,
                                                command.inheritsEnvironment()),
                                        true));
        return configured.successful() ? configured.trimmedOutput() : "";
    }

    private static Command prepare(AccountContext context, Command command, boolean signing) {
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "credential.helper=",
                                "-c",
                                "gpg.ssh.program=ssh-keygen"));
        arguments.addAll(command.arguments().subList(1, command.arguments().size()));
        final Map<String, String> variables = new java.util.LinkedHashMap<>();
        if (command.inheritsEnvironment()) variables.putAll(System.getenv());
        // Inherited overrides must not replace the checked agent or start an interactive helper.
        variables.keySet().removeIf(UnattendedGit::environmentConfiguration);
        variables.put("GIT_SSH_COMMAND", HostKeys.sshCommand(context.paths().xdg(), null));
        final String socket = context.environment().apply("SSH_AUTH_SOCK");
        variables.put("SSH_AUTH_SOCK", socket == null ? "" : socket);
        // A lease may supply its own agent, SSH policy or authorization header.
        variables.putAll(command.environment());
        if (signing) {
            variables.keySet().removeIf(UnattendedGit::environmentConfiguration);
        }
        variables.putAll(environment());
        variables.put("HOME", context.paths().xdg().home().toString());
        variables.put(
                "XDG_CONFIG_HOME", String.valueOf(context.paths().xdg().config().getParent()));
        return copy(command, arguments, variables);
    }

    private static boolean environmentConfiguration(String name) {
        return name.equals("GIT_CONFIG_COUNT")
                || name.equals("GIT_CONFIG_PARAMETERS")
                || name.startsWith("GIT_CONFIG_KEY_")
                || name.startsWith("GIT_CONFIG_VALUE_");
    }

    private static Command copy(
            Command command, List<String> arguments, Map<String, String> variables) {
        final Command prepared =
                new Command(
                        arguments, command.workingDirectory(), variables, command.input(), false);
        final byte[] binary = command.binaryInput();
        final Command bounded = binary == null ? prepared : prepared.withBinaryInput(binary);
        // A command's own limit holds through the preparation.
        final java.time.Duration limit = command.timeout();
        if (limit == null) {
            return bounded;
        }
        return command.limitInstead()
                ? bounded.withLimitInstead(limit)
                : bounded.withTimeout(limit);
    }
}
