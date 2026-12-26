package org.fuin.porelo.app.account;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.jspecify.annotations.Nullable;

/** The words that name a credential to a person: the command that stores it and what it reads. */
public final class CredentialWords {
    private CredentialWords() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Names what a store command expects on standard input, in words; empty when it expects none.
     */
    public static String stdinFor(Credential record, List<String> storeCommand) {
        return storeCommand.isEmpty() || storeCommand.contains("--from-file")
                ? ""
                : "ssh-key".equals(record.kind()) ? "the private key file" : "the secret alone";
    }

    /** Why an https address holding an '@' finds no vault entry by name, and what reaches it. */
    public static final String NO_IMPLIED_TOKEN =
            "an https address holding an '@' takes no implied token: drop the user part from the"
                    + " address, or declare a credential for it";

    /** Validates source and transport combinations independent of installed adapters. */
    public static void checkPossible(Credential record) {
        if (record.source() == Credential.Source.AGENT && !"ssh-key".equals(record.kind()))
            throw new CredentialRefusal("KIND_REFUSED", "an SSH agent supplies an ssh-key");
        if (record.source() == Credential.Source.FILE
                && Objects.requireNonNull(record.location()).endsWith(".pub"))
            throw new CredentialRefusal(
                    "KEY_REFUSED", "a public key cannot sign; name its private half");
        if (record.instance().adapter().equals("git")) {
            final boolean ssh = record.instance().address().startsWith("ssh://");
            if (ssh != "ssh-key".equals(record.kind()))
                throw new CredentialRefusal(
                        "KIND_REFUSED",
                        "git over SSH needs ssh-key; HTTPS needs a token or basic credential");
        }
    }

    /** Ids always come from the person; a missing id is refused by the record constructor. */
    public static Credential named(Credential record) {
        return record;
    }

    /** Returns the shell command whose standard input is the secret alone. */
    public static String storeCommandFor(Credential record) {
        return storeCommandFor(record, null);
    }

    /**
     * Returns the store command, reading the secret from a file on this machine when one is given.
     */
    public static String storeCommandFor(Credential record, @Nullable String fromFile) {
        return storeArgumentsFor(record, fromFile).stream()
                .map(CredentialWords::shell)
                .collect(java.util.stream.Collectors.joining(" "));
    }

    /** Returns a store command as arguments; it never includes a secret. */
    public static List<String> storeArgumentsFor(Credential record) {
        return storeArgumentsFor(record, null);
    }

    /** Returns a store command as arguments, reading a file on that machine when one is given. */
    public static List<String> storeArgumentsFor(Credential record, @Nullable String fromFile) {
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "porelo",
                                "credentials",
                                "declare",
                                "--id",
                                record.id(),
                                "--instance",
                                record.instance().adapter() + "@" + record.prefix(),
                                "--holder",
                                record.holder().kind()
                                        + (record.holder().identity() == null
                                                ? ""
                                                : ":" + record.holder().identity()),
                                "--kind",
                                record.kind()));
        if (record.exception() != null)
            args.addAll(
                    List.of(
                            "--service",
                            record.exception().service()
                                    + (record.exception().functions().isEmpty()
                                            ? ""
                                            : ":"
                                                    + String.join(
                                                            ",", record.exception().functions()))));
        if (record.account() != null) args.addAll(List.of("--account", record.account().login()));
        record.parameters().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(
                        entry ->
                                args.addAll(
                                        List.of(
                                                "--parameter",
                                                entry.getKey() + "=" + entry.getValue())));
        if (record.expires() != null) args.addAll(List.of("--expires", record.expires()));
        if (record.source() != Credential.Source.VAULT)
            args.addAll(
                    List.of("--source", record.source().name().toLowerCase(java.util.Locale.ROOT)));
        if (record.location() != null) args.addAll(List.of("--location", record.location()));
        if (fromFile != null && !fromFile.isBlank()) args.addAll(List.of("--from-file", fromFile));
        args.add("--json");
        return List.copyOf(args);
    }

    private static String shell(String value) {
        return value.matches("[a-zA-Z0-9_@:/.,=-]+")
                ? value
                : "'" + value.replace("'", "'\"'\"'") + "'";
    }

    /** Parses the shell quoting used only by the generated command. */
    public static List<String> argumentsOf(String command) {
        final List<String> result = new ArrayList<>();
        final StringBuilder word = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            final char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else word.append(c);
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '<') break;
            else if (Character.isWhitespace(c)) {
                if (!word.isEmpty()) {
                    result.add(word.toString());
                    word.setLength(0);
                }
            } else word.append(c);
        }
        if (!word.isEmpty()) result.add(word.toString());
        return List.copyOf(result);
    }
}
