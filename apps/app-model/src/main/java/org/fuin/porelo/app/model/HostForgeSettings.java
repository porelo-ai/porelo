package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * The host's root-owned forge settings, read in this one place for every person's host command:
 * {@code porelo host push | pull}, {@code porelo host forge-token} and the pull-request reader.
 *
 * @param name the forge's name, which forms the id its credentials are declared under
 * @param account the forge's account
 * @param accounts how many {@code account=} lines the file holds
 * @param port the forge's {@code git_port}, or 0 when the file names none, names it more than once
 *     or names no valid port
 */
public record HostForgeSettings(String name, String account, int accounts, int port) {
    /** The adapter the host's follow names for the forge it runs. */
    public static final String ADAPTER = "forgejo";

    /** The host's root-owned forge settings. */
    public static final Path FILE = Path.of("/etc/porelo-host/forge.conf");

    /** The words for a file that is absent, unreadable, not UTF-8 or not root's alone. */
    public static final String NOT_ROOTS =
            "the forge settings are not a plain file root alone can change";

    /** Reads the same checked UTF-8 file for every consumer; null means absent or refused. */
    public static @Nullable HostForgeSettings read(Path file, RootOwnedFile.Attributes attributes) {
        final String text;
        try {
            final byte[] bytes = RootOwnedFile.read(file, 64 * 1024, attributes, 0);
            text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
        } catch (IOException | IllegalArgumentException ex) {
            return null;
        }
        String name = "";
        String account = "";
        String port = "";
        int accounts = 0;
        int ports = 0;
        for (String raw : text.split("\n", -1)) {
            final String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.startsWith("name=")) name = line.substring(5);
            else if (line.startsWith("account=")) {
                account = line.substring(8);
                accounts++;
            } else if (line.startsWith("git_port=")) {
                port = line.substring(9);
                ports++;
            }
        }
        final boolean usablePort =
                ports == 1 && port.matches("[1-9][0-9]{0,4}") && Integer.parseInt(port) <= 65535;
        return new HostForgeSettings(
                name, account, accounts, usablePort ? Integer.parseInt(port) : 0);
    }

    /**
     * Why the settings read from {@code file} are refused, in the words every person's host command
     * prints after {@code porelo: }; null when they are usable.
     *
     * @param settings what {@link #read} returned
     * @param file where they were read, named in the port's refusal
     * @param port whether the command reaches the forge and so needs its port
     */
    public static @Nullable String refusal(
            @Nullable HostForgeSettings settings, Path file, boolean port) {
        if (settings == null) return NOT_ROOTS;
        if (!settings.validAccount())
            return "the forge settings name no single valid forge account";
        if (!settings.validName()) return "the forge settings name no valid forge";
        if (port && !settings.validPort()) return file + " names no valid git_port";
        return null;
    }

    /** Whether the settings name one valid forge account. */
    public boolean validAccount() {
        return accounts == 1 && account.matches("[a-z_][a-z0-9_-]{0,31}");
    }

    /**
     * Whether the name can form the id the person's host commands declare their credentials under.
     */
    public boolean validName() {
        return name.matches("[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?");
    }

    /** Whether the settings name the forge's {@code git_port} exactly once, as a valid port. */
    public boolean validPort() {
        return port > 0;
    }

    /**
     * The forge's address on this host, where the person's, the lent and every task's token reach
     * it alike.
     *
     * @return {@code http://127.0.0.1:<git_port>/}.
     */
    public String address() {
        return "http://127.0.0.1:" + port + "/";
    }

    /**
     * The forge as an instance credentials are declared at: the adapter the host's follow names for
     * it, at the address above.
     *
     * @return The instance.
     */
    public Credential.Instance instance() {
        return new Credential.Instance(ADAPTER, address(), null);
    }

    /**
     * Returns what the person's use of the forge's API needs: their token at the host's forge, for
     * the service and function given.
     *
     * @param service The service, such as {@code build} or {@code review}.
     * @param function Its function, or {@code null} for the whole service.
     * @return The need, held by the person.
     */
    public CredentialNeed personNeed(final String service, final @Nullable String function) {
        return new CredentialNeed(
                instance(), service, function, NeedCredentials.PERSON, null, null);
    }

    /**
     * The id the person's token at the host's forge is declared under: after the forge's name, so
     * that two hosts' forges keep two records.
     *
     * @return An id of the form credentials take.
     */
    public String personId() {
        final String id =
                ("host-" + name.replaceAll("[^a-z0-9-]", "-") + "-person").replaceAll("-{2,}", "-");
        return id.length() > 63 ? id.substring(0, 63).replaceAll("-+$", "") : id;
    }
}
