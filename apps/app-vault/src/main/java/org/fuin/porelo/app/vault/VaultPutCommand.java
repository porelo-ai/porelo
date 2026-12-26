package org.fuin.porelo.app.vault;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Stores one credential in the vault.
 *
 * <p><strong>The value is read from standard input, never from an argument.</strong> A command-line
 * argument is visible in the host's process list to every user on the machine for as long as the
 * command runs, and it lands in the shell history afterwards. Neither is acceptable for the thing
 * this tool exists to protect.
 */
@Command(
        name = "put",
        mixinStandardHelpOptions = true,
        description = "Stores a credential, read from standard input.")
public class VaultPutCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "<name>",
            description =
                    "Name to store it under: the provider it is for, as 'porelo providers'"
                            + " lists them.")
    private String name;

    @picocli.CommandLine.Option(
            names = "--type",
            paramLabel = "<kind>",
            description =
                    "Kind of credential, as the agent names it, for example 'oauth'."
                            + " Stored with the entry, so no task has to repeat it.")
    private @Nullable String type;

    @picocli.CommandLine.Option(
            names = "--from-file",
            paramLabel = "<path>",
            description =
                    "Reads the value from this file ON THIS MACHINE, instead of from"
                            + " standard input. For a key that is already here: nothing has to be sent,"
                            + " and an interface can ask for this without ever holding the value.")
    private @Nullable String fromFile;

    @picocli.CommandLine.Option(
            names = "--setting",
            paramLabel = "<name>=<value>",
            description =
                    "A setting that goes with the credential and is not secret, for example"
                            + " 'token_url=https://auth.example.com/token'. Repeatable. Settings are configuration:"
                            + " they are listed and printed, so no secret belongs in one.")
    private java.util.Map<String, String> settings = new java.util.LinkedHashMap<>();

    @picocli.CommandLine.Option(
            names = "--json",
            description =
                    "Answers {\"name\", \"stored\"} alone on standard output, 'stored' false when the"
                            + " entry already held exactly this; every other line goes to standard error."
                            + " Never any part of the value.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * What a person types at: the console's reads without echo, as a test can hand them too.
     *
     * <p>{@link java.io.Console} cannot be made in a test, so the reads {@link #valueFrom} wires
     * are asked of this, and only {@link #of} touches the console itself.
     */
    public interface Typing {

        /**
         * Reads one line without echo, after a prompt.
         *
         * @param prompt What to show first.
         * @return The line, or {@code null} at end of input.
         */
        char[] withPrompt(String prompt);

        /**
         * Reads one further line without echo and without a prompt.
         *
         * @return The line, or {@code null} at end of input.
         */
        char[] next();

        /**
         * Reads from a console.
         *
         * @param console The console.
         * @return Its reads.
         */
        static Typing of(final java.io.Console console) {
            return new Typing() {
                @Override
                public char[] withPrompt(final String prompt) {
                    return console.readPassword("%s", prompt);
                }

                @Override
                public char[] next() {
                    return console.readPassword();
                }
            };
        }
    }

    /**
     * Reads the credential from a person at a terminal or from standard input, and leaves standard
     * input open.
     *
     * <p><strong>Never closed.</strong> Closing a reader over standard input closes descriptor 0,
     * and the next file opened takes that number - here the vault itself. The passphrase prompt
     * that follows then switched echo off on a regular file and failed with "Inappropriate ioctl
     * for device", every time the vault was locked.
     *
     * <p><strong>At a terminal, echo is off from the prompt to the last line read</strong> ({@link
     * EchoOff}): a pasted key is many reads, and {@code readPassword} alone turned echo back on
     * between them.
     *
     * @param name The entry's name, for the prompt.
     * @param tty What a person types at, or {@code null} when standard input is no terminal.
     * @param in Standard input.
     * @param kind The entry's kind, or {@code null}.
     * @param terminal Runs {@code stty} to hold the terminal's echo off while {@code tty} is read.
     * @return The value, stripped, or empty when there was none.
     * @throws IOException If standard input cannot be read.
     * @throws VaultException If a pasted key stops before its end line.
     */
    public static String valueFrom(
            String name,
            @org.jspecify.annotations.Nullable Typing tty,
            java.io.InputStream in,
            @org.jspecify.annotations.Nullable String kind,
            org.fuin.porelo.core.process.CommandRunner terminal)
            throws IOException {
        final BufferedReader piped =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        if (tty == null) {
            return VaultPutting.grantValue(
                    readValue(false, () -> new char[0], () -> null, piped), kind);
        }
        return VaultPutting.grantValue(typed(name, tty, kind, terminal, piped), kind);
    }

    /**
     * Reads what a person types, a pasted key's many reads as one wait of the step log, whose lines
     * are written while the terminal has its echo.
     */
    private static String typed(
            final String name,
            final Typing tty,
            final @Nullable String kind,
            final org.fuin.porelo.core.process.CommandRunner terminal,
            final BufferedReader piped)
            throws IOException {
        final AtomicBoolean over = new AtomicBoolean();
        try (PersonWait wait = PersonWait.begun(StepLog.Name.WAIT_SECRET)) {
            final String value;
            try (EchoOff held = EchoOff.hold(terminal)) {
                value =
                        readValue(
                                true,
                                () -> noting(tty.withPrompt(prompt(name, kind)), over),
                                // A pasted key's further lines: asked again, the prompt would land
                                // between them.
                                () -> noting(tty.next(), over),
                                piped);
            } catch (final VaultException ex) {
                if (over.get()) {
                    // The input ended within a key: the rest of the answer never came.
                    wait.unanswered();
                }
                throw ex;
            }
            if (over.get()) {
                wait.unanswered();
            } else {
                wait.answered();
            }
            return value;
        }
    }

    /** Hands a line read on, and notes whether it was the end of the input. */
    private static char[] noting(final char[] line, final AtomicBoolean over) {
        over.set(line == null);
        return line;
    }

    /**
     * Returns what a person is asked for: the client secret for a grant, the value for anything
     * else, and how a pasted key that stopped short is ended.
     *
     * <p>A paste that stops before its {@code -----END} line leaves the read waiting, as the
     * terminal is still open; only end of input or a signal tells it the paste is over, and the
     * prompt is the one place a person sees before that.
     *
     * @param name The entry's name.
     * @param kind The entry's kind, or {@code null}.
     * @return The prompt.
     */
    public static String prompt(String name, @org.jspecify.annotations.Nullable String kind) {
        return VaultPutting.isGrantKind(kind)
                ? "Client secret for '" + name + "' (none for a public client: press Enter): "
                : "Value for '"
                        + name
                        + "' (a pasted key is read to its -----END line; Ctrl-D refuses one cut"
                        + " short, Ctrl-C quits): ";
    }

    /**
     * Reads the credential, without putting it on the screen when a person is typing it.
     *
     * <p><strong>This was a leak, and the product contradicted itself about it.</strong> The vault
     * passphrase has always been read through {@code Console.readPassword}, which does not echo. A
     * credential was read with a plain {@code readLine}, so pasting one into a terminal printed it
     * and left it in the scrollback - which many terminals persist to disk. Advice to "store it at
     * the machine rather than over the wire" was therefore recommending the path that wrote the
     * secret down.
     *
     * <p>The piped form stays exactly as it was. {@code printf %s ... | porelo vault put} is how
     * scripts do this and how the acceptance suite does it, and there is no terminal there to not
     * echo to.
     *
     * @param interactive Whether a person is typing at a terminal.
     * @param typed Reads without echo. Called only when {@code interactive}.
     * @param piped Standard input. Read only when not {@code interactive}.
     * @return The value, stripped, or empty when there was none.
     * @throws IOException If standard input cannot be read.
     */
    public static String readValue(
            boolean interactive, java.util.function.Supplier<char[]> typed, BufferedReader piped)
            throws IOException {
        return readValue(interactive, typed, typed, piped);
    }

    /**
     * Reads the credential, and at a terminal reads a pasted key file to its last line.
     *
     * <p><strong>{@code readPassword} reads one line.</strong> A key pasted at the prompt therefore
     * arrived as its {@code -----BEGIN} line alone, and the vault called that a key of the wrong
     * algorithm. A first line that is armour is now followed by further reads, with no prompt, to
     * the {@code -----END} line - the same text a pipe or {@code --from-file} hands over.
     *
     * @param interactive Whether a person is typing at a terminal.
     * @param typed Reads the first line without echo, with the prompt. Called only when {@code
     *     interactive}.
     * @param typedOn Reads each further line of a pasted key without echo and without a prompt.
     * @param piped Standard input. Read only when not {@code interactive}.
     * @return The value, stripped, or empty when there was none; a key file whole.
     * @throws IOException If standard input cannot be read.
     * @throws VaultException If a pasted key ends, or runs past {@value #PASTED_KEY_LINES} lines,
     *     before its {@code -----END} line; nothing is stored then.
     */
    public static String readValue(
            boolean interactive,
            java.util.function.Supplier<char[]> typed,
            java.util.function.Supplier<char[]> typedOn,
            BufferedReader piped)
            throws IOException {
        if (interactive) {
            final char[] secret = typed.get();
            if (secret == null) {
                return "";
            }
            try {
                if (!new String(secret).strip().startsWith("-----BEGIN")) {
                    return new String(secret).strip();
                }
                return pastedKey(secret, typedOn);
            } finally {
                // The String is what gets stored, so this only shortens one copy's life. Worth
                // doing anyway: it is the copy that exists for no reason after this point.
                java.util.Arrays.fill(secret, '\0');
            }
        }
        final String line = piped.readLine();
        if (line == null) {
            return "";
        }
        if (line.strip().startsWith("-----BEGIN")) {
            // A key file is many lines, and this read one. '< ~/.ssh/id_ed25519' therefore stored
            // the armour line alone, warned that it "contains spaces", and failed days later when
            // something tried to sign with it. The whole file is read when the first line says that
            // is what this is.
            final StringBuilder whole = new StringBuilder(line).append('\n');
            String next = piped.readLine();
            while (next != null) {
                whole.append(next).append('\n');
                next = piped.readLine();
            }
            return whole.toString();
        }
        return line.strip();
    }

    /** More lines than any key file has: a paste that never ends is not read forever. */
    static final int PASTED_KEY_LINES = 200;

    /**
     * Reads a key pasted at the prompt on to its {@code -----END} line, laid out as the file is.
     *
     * @param first The armour line, already read; the caller wipes it.
     * @param typedOn Reads the next line without echo or prompt; {@code null} at end of input.
     * @return The key file's text, each line ended by a newline.
     * @throws VaultException If the paste ends or runs past the bound first.
     */
    private static String pastedKey(
            final char[] first, final java.util.function.Supplier<char[]> typedOn) {
        final StringBuilder whole = new StringBuilder().append(first).append('\n');
        int read = 1;
        while (read < PASTED_KEY_LINES) {
            final char[] next = typedOn.get();
            if (next == null) {
                break;
            }
            read++;
            try {
                whole.append(next).append('\n');
                if (new String(next).strip().startsWith("-----END")) {
                    return whole.toString();
                }
            } finally {
                java.util.Arrays.fill(next, '\0');
            }
        }
        // Nothing is stored, so the lines read are not kept either.
        for (int at = 0; at < whole.length(); at++) {
            whole.setCharAt(at, '\0');
        }
        throw new VaultException(
                "the key pasted at the prompt is incomplete: "
                        + read
                        + (read == 1 ? " line" : " lines")
                        + " read"
                        + (read >= PASTED_KEY_LINES ? ", the most a key has," : "")
                        + " and no -----END line; nothing was stored. Paste it whole, or store the"
                        + " file with --from-file <file>.");
    }

    @Override
    public Integer call() throws IOException {

        final PrintWriter answer = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        // With --json, standard output holds the answer alone, so a play can read it whole.
        final PrintWriter out = json ? err : answer;

        try {
            if (NeedCredentials.isForgeCredential(context, name)) {
                throw new VaultPutting.Invalid(
                        VaultPutting.Problem.NAME,
                        "'"
                                + name
                                + "' names a forge credential; use porelo credentials declare;"
                                + " nothing was stored");
            }
            // Also checked in the service; here it refuses before any input is read.
            VaultPutting.requireName(name);
            final String refusal = context.declaredProviders().refusal(name);
            if (refusal != null) {
                throw new VaultPutting.Invalid(
                        VaultPutting.Problem.NAME, refusal + "; nothing was stored");
            }
        } catch (VaultPutting.Invalid ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        }

        String value;
        if (fromFile == null) {
            final java.io.Console console = System.console();
            if (context.input().terminal() && (console == null || !console.isTerminal())) {
                err.println(
                        "porelo: no console can hide the value; pipe the value on standard input to porelo vault put "
                                + name);
                err.flush();
                return 2;
            }
            try {
                value =
                        valueFrom(
                                name,
                                context.input().terminal() && console != null
                                        ? Typing.of(console)
                                        : null,
                                context.input().stream(),
                                type,
                                context.runner());
            } catch (final VaultException ex) {
                err.println("porelo: " + ex.getMessage());
                err.flush();
                return 65;
            }
        } else {
            // The machine reads its own disk. This is what lets an interface offer "use the key
            // that is already here" without the value crossing a socket or a person retyping it.
            try {
                value = java.nio.file.Files.readString(java.nio.file.Path.of(fromFile));
            } catch (final IOException ex) {
                err.println("porelo: cannot read " + fromFile + ": " + ex.getMessage());
                err.flush();
                return 70;
            }
        }
        final VaultPutting.Result result;
        try {
            final org.fuin.porelo.agent.api.ProviderDefinition provider =
                    context.providers().get(name);
            result =
                    provider != null && ProviderCredentials.takes(type, value)
                            ? putProvider(provider, value)
                            : new VaultPutting(
                                            context.vault(),
                                            this::openerForPutting,
                                            context.runner())
                                    .put(
                                            new VaultPutting.Request(
                                                    name, value, type, settings, fromFile),
                                            read -> reportRead(read, out));
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        } catch (VaultPutting.Invalid ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return switch (ex.problem()) {
                case NAME -> 64;
                case PUBLIC_KEY -> 70;
                case EMPTY, SETTINGS -> 2;
            };
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        final org.fuin.porelo.vault.VaultEntry entry = result.entry();
        final boolean written = result.written();
        final String stored = entry.value();
        type = entry.type();
        if (json) {
            final java.util.Map<String, Object> said = new java.util.LinkedHashMap<>();
            said.put("name", name);
            said.put("stored", written);
            answer.println(org.fuin.porelo.contracts.base.Json.write(said));
            answer.flush();
        }
        if (written) {
            // The value is never echoed, not even truncated: a terminal scrollback is a file.
            out.println(
                    "stored    "
                            + name
                            + " ("
                            + (type == null ? "kind not stated" : type)
                            + ", "
                            + stored.length()
                            + " characters)");
            entry.settings()
                    .forEach((setting, text) -> out.println("setting   " + setting + " = " + text));
            // Stored all the same - some providers issue nothing else - but said, so the one
            // long-lived secret left is known to whoever can replace it.
            if (CredentialLifetime.endless(entry, null)) {
                out.println("expires   " + CredentialLifetime.SAID);
            }
        } else {
            // Nothing written and nothing of the value said: only that the entry holds it already.
            out.println("unchanged " + name);
        }
        // Said either way: a put that changed nothing still names what reads the entry, or that
        // nothing will.
        VaultEntryUse.report(context, name, type, out, err);
        final String suspicious = entry.suspicious();
        if (suspicious != null) {
            err.println("porelo: check what you stored - " + suspicious);
            err.flush();
        }
        out.flush();
        return 0;
    }

    /**
     * Keeps a key or a token of a provider as that provider's record, of the kind given or an API
     * key, replacing the record of its kind.
     */
    private VaultPutting.Result putProvider(
            final org.fuin.porelo.agent.api.ProviderDefinition provider, final String given) {
        final String value = fromFile == null ? given : VaultPutting.fileValue(given, type);
        final String kind = type == null ? ProviderCredentials.API_KEY : type;
        if (value.isEmpty()) {
            throw new VaultPutting.Invalid(
                    VaultPutting.Problem.EMPTY,
                    "nothing on standard input. Use: echo <secret> | porelo vault put " + name);
        }
        final String malformed = CredentialLifetime.malformedEnd(settings);
        if (malformed != null) {
            throw new VaultPutting.Invalid(
                    VaultPutting.Problem.SETTINGS, malformed + "; nothing was stored");
        }
        final org.fuin.porelo.vault.VaultEntry entry;
        try {
            entry = new org.fuin.porelo.vault.VaultEntry(value, kind, settings);
        } catch (IllegalArgumentException ex) {
            throw new VaultPutting.Invalid(
                    VaultPutting.Problem.SETTINGS, String.valueOf(ex.getMessage()));
        }
        // The vault is asked for after the value is checked, as a plain put does.
        openerForPutting();
        final ProviderCredentials providers = new ProviderCredentials(context);
        final java.util.Map<String, org.fuin.porelo.vault.VaultEntry> scratch =
                new java.util.LinkedHashMap<>();
        scratch.put(name, entry);
        final boolean unchanged =
                providers
                        .held(provider, kind, java.util.List.of())
                        .map(held -> held.view().equals(entry))
                        .orElse(false);
        if (!unchanged) {
            try {
                providers.keep(provider, scratch, name, null);
            } catch (IOException ex) {
                throw new VaultException("cannot keep the credential: " + ex.getMessage());
            }
        }
        return new VaultPutting.Result(entry, !unchanged);
    }

    /** Maps a key preparation event to the terminal's existing output. */
    private static void reportRead(final VaultPutting.Read read, final PrintWriter out) {
        if (read.converted()) {
            out.println(
                    "read      an OpenSSH-wrapped key; converted a copy to PEM to store it"
                            + " (your file is untouched)");
        } else {
            out.println("read      " + read.algorithm() + "; this machine can sign with it");
        }
    }

    /** Obtains an opener after input has been read, without prompting a pipe. */
    private org.fuin.porelo.vault.VaultFile.Opener openerForPutting() {
        if (!context.input().terminal() && context.opener().isEmpty()) {
            if (!context.vault().exists()) {
                throw new VaultException(
                        "there is no vault; create it with porelo vault init --passphrase-command"
                                + " first");
            }
            context.requirePassphraseSlot();
            throw new VaultException(
                    "the vault is shut and there is no terminal to ask its passphrase; run porelo"
                            + " vault unlock --passphrase-command first (or --passphrase-stdin)");
        }
        return context.requireOpener();
    }
}
