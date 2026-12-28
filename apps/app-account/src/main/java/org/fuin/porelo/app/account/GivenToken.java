package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Option;

/**
 * The forge's token a person gives for one command, at their terminal: typed, or from their
 * KeePassXC database, whose master password KeePassXC's own program asks for. It is asked for once
 * the forge waits for it, once per command, and kept nowhere.
 */
public final class GivenToken {

    /** The entry of the KeePassXC database whose password is the token. */
    static final String ENTRY = "forge-central-token";

    /** More than any forge's token has. */
    private static final int MOST_BYTES = 8192;

    @Option(
            names = "--ask-token",
            description =
                    "Asks for the forge's token at the terminal, for this one command; it is"
                            + " kept nowhere.")
    private boolean ask;

    @Option(
            names = "--token-from-keepassxc",
            paramLabel = "FILE",
            description =
                    "Reads the forge's token for this one command from the entry"
                            + " forge-central-token of this KeePassXC database, whose master password"
                            + " KeePassXC's own program asks for at the terminal.")
    private @Nullable Path database;

    /** What a person does about an organization whose forge waits for a token. */
    public static final String NEEDED =
            "the forge says who owns the organization only to a token: give yours once, in a"
                    + " terminal, with --ask-token, or with --token-from-keepassxc and your"
                    + " KeePassXC database";

    private @Nullable String taken;

    /** The one organization the token was asked for. */
    private @Nullable OrganizationForge taker;

    /** The person's terminal. */
    public interface Terminal {

        /** Tells whether somebody can answer there. */
        boolean there();

        /** Asks for a secret that is not shown. */
        char @Nullable [] secret(String prompt);

        /** Returns KeePassXC's programs, which ask there. */
        KeePassXcPrograms programs();

        /**
         * Runs a program at the terminal, which asks there itself.
         *
         * @param program What to start.
         * @return Its standard output, or {@code null} when it did not end well.
         */
        byte @Nullable [] answer(ProcessBuilder program) throws IOException;
    }

    private Terminal terminal = new Own();

    /**
     * Asks at another terminal, for a test, which has neither one nor KeePassXC.
     *
     * @param other The terminal.
     */
    public void at(final Terminal other) {
        terminal = other;
    }

    /**
     * Tells whether a token was offered.
     *
     * @return Whether one of the two options was named.
     */
    public boolean named() {
        return ask || database != null;
    }

    /**
     * Refuses the options together, or where nothing asks the forge.
     *
     * @param reads Whether the command reads the organization anew.
     * @param reading The option that makes it do so.
     * @throws Refused {@code usage}.
     */
    public void check(final boolean reads, final String reading) {
        if (ask && database != null) {
            throw usage("--ask-token and --token-from-keepassxc exclude each other");
        }
        if (named() && !reads) {
            throw usage("a forge's token is given with " + reading);
        }
    }

    /**
     * Takes the token for one organization, once its forge waits for it; asked for a second time,
     * it is the same one. It is given for that organization alone, so settings that change while a
     * person types it refuse it.
     *
     * @param machine The machine.
     * @param organization Whose forge waits.
     * @return The token.
     * @throws Refused {@code usage} without a terminal or for what is no token, {@code no-token}
     *     when none was given, {@code cannot-say} when KeePassXC does not give one, {@code
     *     moved-on} when the settings changed meanwhile or the token was given for another
     *     organization.
     * @throws IOException When KeePassXC's program cannot be started, or the settings cannot be
     *     read.
     */
    public String read(final AccountContext machine, final OrganizationForge organization)
            throws IOException {
        final String before = taken(organization);
        if (before != null) {
            return before;
        }
        final Optional<OrganizationForge> stated = OrganizationForge.stated(machine);
        final String given = asked(machine);
        if (!stated.equals(OrganizationForge.stated(machine))) {
            throw anothers();
        }
        taker = organization;
        taken = given;
        return given;
    }

    /**
     * Returns the token taken so far, for the organization it was asked for.
     *
     * @param organization Whose forge would get it.
     * @return It, or {@code null} while nothing waited for it.
     * @throws Refused {@code moved-on} when it was given for another organization.
     */
    public @Nullable String taken(final OrganizationForge organization) {
        if (taken != null && !organization.equals(taker)) {
            throw anothers();
        }
        return taken;
    }

    private static Refused anothers() {
        return new Refused(
                Refused.MOVED_ON,
                "this computer's settings changed to another organization after the forge's token was"
                        + " asked for, so the token was not sent there: ask again",
                null);
    }

    /**
     * Tells whether a read waits for the forge, which was asked without a token.
     *
     * @param answers What was read.
     * @return Whether it does.
     */
    public static boolean waitedFor(final OrganizationQuestions answers) {
        return answers.waiting()
                .map(OrganizationQuestions.Waiting::kind)
                .filter(ForgeDirectory.NO_TOKEN::equals)
                .isPresent();
    }

    /**
     * Tells whether a change goes on with this token once its read waits for one. A machine with a
     * vault keeps its own words where none was offered: its token belongs there.
     *
     * @param machine The machine.
     * @param answers What was read.
     * @return Whether to read again with the token.
     * @throws Refused {@code forge-token-needed} without a token and a vault.
     */
    public boolean wanted(final AccountContext machine, final OrganizationQuestions answers) {
        return waitedFor(answers) && offered(machine);
    }

    private boolean offered(final AccountContext machine) {
        if (!named() && !machine.hasVault()) {
            throw new Refused(Refused.FORGE_TOKEN_NEEDED, NEEDED, null);
        }
        return named();
    }

    /**
     * Makes a change's identity source ask the forge with this token once it says nothing without
     * one. A change judges its organization anew from the founding commit on, whatever this machine
     * trusted before.
     *
     * @param machine The machine.
     * @param organization Whose forge is asked.
     * @param without Asks the forge with what this machine holds.
     * @param with Asks it with a token.
     * @return The source.
     */
    public IdentitySource over(
            final AccountContext machine,
            final OrganizationForge organization,
            final IdentitySource without,
            final Function<String, IdentitySource> with) {
        return new Asking(machine, organization, without, with);
    }

    private final class Asking implements IdentitySource {
        private final AccountContext machine;
        private final OrganizationForge organization;
        private final Function<String, IdentitySource> with;
        private IdentitySource asked;

        Asking(
                final AccountContext machine,
                final OrganizationForge organization,
                final IdentitySource without,
                final Function<String, IdentitySource> with) {
            this.machine = machine;
            this.organization = organization;
            this.asked = without;
            this.with = with;
        }

        @Override
        public Optional<Keys> keys(final String login) {
            return asked.keys(login);
        }

        @Override
        public Optional<Keys> keys(final String login, final String fingerprint) {
            return asked.keys(login, fingerprint);
        }

        @Override
        public Optional<Boolean> owns(final String organisation, final String login) {
            final Optional<Boolean> said = asked.owns(organisation, login);
            if (said.isPresent()
                    || !ForgeDirectory.NO_TOKEN.equals(asked.cannotSay().orElse(null))
                    || !offered(machine)) {
                return said;
            }
            try {
                asked = with.apply(read(machine, organization));
            } catch (IOException ex) {
                throw saysNothing("the forge's token cannot be taken: " + ex.getMessage());
            }
            return asked.owns(organisation, login);
        }

        @Override
        public Optional<String> cannotSay() {
            return asked.cannotSay();
        }
    }

    private String asked(final AccountContext machine) throws IOException {
        if (!terminal.there()) {
            throw usage(
                    "the forge's token is given at a terminal, and this command has none on its"
                            + " standard input and output");
        }
        return database == null ? typed() : kept(machine, database.toAbsolutePath());
    }

    private String typed() {
        final char[] typed = terminal.secret("Forge token: ");
        try {
            return token(typed == null ? "" : new String(typed), "no token was typed");
        } finally {
            if (typed != null) {
                Arrays.fill(typed, '\0');
            }
        }
    }

    private String kept(final AccountContext machine, final Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw usage("--token-from-keepassxc names no file");
        }
        final KeePassXcPrograms found = terminal.programs();
        if (Files.notExists(found.cli(), LinkOption.NOFOLLOW_LINKS)) {
            throw saysNothing(
                    "KeePassXC is not installed here: "
                            + found.cli()
                            + " is not there; give the token with --ask-token");
        }
        final String refused = found.writers().refusal(found.cli());
        if (refused != null) {
            throw saysNothing(refused);
        }
        final ProcessBuilder program =
                KeePassXcPrograms.builder(
                        found.call(
                                machine,
                                found.cli(),
                                "show",
                                "-s",
                                "-a",
                                "Password",
                                file.toString(),
                                ENTRY));
        // The master password is typed at the terminal here, in the terminal's own encoding.
        for (final String name : List.of("LC_ALL", "ENCODING_OVERRIDE")) {
            final String own = machine.environment().apply(name);
            if (own == null) {
                program.environment().remove(name);
            } else {
                program.environment().put(name, own);
            }
        }
        final byte[] answer = terminal.answer(program);
        if (answer == null) {
            throw saysNothing(
                    "KeePassXC gave no token: see that the master password is right and that the"
                            + " database has an entry "
                            + ENTRY
                            + " at its top");
        }
        try {
            return token(
                    new String(answer, StandardCharsets.UTF_8),
                    "the entry " + ENTRY + " has no password");
        } finally {
            Arrays.fill(answer, (byte) 0);
        }
    }

    private static String token(final String given, final String none) {
        final String token = given.strip();
        if (token.isEmpty()) {
            throw new Refused(Refused.NO_TOKEN, none, null);
        }
        if (token.length() > MOST_BYTES
                || !token.chars().allMatch(each -> each > ' ' && each < 0x7f)) {
            throw usage("the token is not one printable line");
        }
        return token;
    }

    private static Refused usage(final String words) {
        return new Refused(Refused.USAGE, words, null);
    }

    private static Refused saysNothing(final String words) {
        return new Refused(Refused.CANNOT_SAY, words, null);
    }

    /** This process's own terminal. */
    private static final class Own implements Terminal {

        @Override
        public boolean there() {
            return TerminalQuestions.there();
        }

        @Override
        public char @Nullable [] secret(final String prompt) {
            return TerminalQuestions.secret(prompt);
        }

        @Override
        public KeePassXcPrograms programs() {
            return KeePassXcPrograms.here();
        }

        @Override
        public byte @Nullable [] answer(final ProcessBuilder program) throws IOException {
            final Process started =
                    program.redirectInput(ProcessBuilder.Redirect.INHERIT)
                            .redirectError(ProcessBuilder.Redirect.INHERIT)
                            .start();
            final byte[] read = started.getInputStream().readNBytes(MOST_BYTES + 1);
            started.getInputStream().close();
            return TerminalPrograms.waitFor(started) == 0 ? read : null;
        }
    }
}
