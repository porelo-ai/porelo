package org.fuin.porelo.app;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * The port on this machine's loopback that the person's client signs in at, as the local
 * installation's root-owned record names it for one person.
 *
 * @param port The port, or {@code null} when the record is absent, refused or another person's.
 * @param refused Why a record that stands is refused, naming it; otherwise {@code null}.
 */
public record PersonsClientPort(@Nullable Integer port, @Nullable String refused) {

    /** The record, under the host's configuration directory. */
    public static final String FILE = "local.json";

    private static final int MOST_BYTES = 64 * 1024;

    private static final BigInteger LOWEST = BigInteger.valueOf(1024);

    private static final BigInteger HIGHEST = BigInteger.valueOf(65535);

    private static final String PERSON = "person";

    private static final String PORT = "matrix_port";

    private static final PersonsClientPort NONE = new PersonsClientPort(null, null);

    /**
     * Reads the port set for the account this process runs as.
     *
     * @param paths Where the host's configuration directory is.
     * @return The port, none, or why the record is refused.
     */
    public static PersonsClientPort of(final PoreloPaths paths) {
        return read(
                paths.hostDirectory().resolve(FILE),
                HostCentral.ATTRIBUTES,
                AccountOwner.current().login());
    }

    /**
     * Reads the port a record sets for one login.
     *
     * @param file The record.
     * @param attributes Where each path's owner and mode are read from.
     * @param login The login the port is asked for.
     * @return The port, none, or why the record is refused.
     */
    public static PersonsClientPort read(
            final Path file, final RootOwnedFile.Attributes attributes, final String login) {
        final byte[] bytes;
        try {
            bytes = RootOwnedFile.read(file, MOST_BYTES, attributes, 0);
        } catch (NoSuchFileException ex) {
            return NONE;
        } catch (FileSystemException ex) {
            return refused(file + " cannot be read: " + ex);
        } catch (IOException | IllegalArgumentException ex) {
            return refused(file + " is not a plain file root alone can change: " + ex.getMessage());
        }
        final Object document;
        try {
            document =
                    Json.parseNumberTypes(
                            StandardCharsets.UTF_8
                                    .newDecoder()
                                    .onMalformedInput(CodingErrorAction.REPORT)
                                    .decode(ByteBuffer.wrap(bytes))
                                    .toString());
        } catch (CharacterCodingException ex) {
            return refused(file + " is not UTF-8");
        } catch (JsonException ex) {
            return refused(file + " is not JSON: " + ex.getMessage());
        }
        if (!(document instanceof Map<?, ?> members)) {
            return refused(file + " holds no object");
        }
        for (final Object name : members.keySet()) {
            if (!PERSON.equals(name) && !PORT.equals(name)) {
                return refused(file + " names a member other than " + PERSON + " and " + PORT);
            }
        }
        if (!(members.get(PERSON) instanceof String person) || person.isBlank()) {
            return refused(file + " names no valid " + PERSON);
        }
        // The number's type is kept, so 8448.0 is no port.
        if (!(members.get(PORT) instanceof BigInteger port)
                || port.compareTo(LOWEST) < 0
                || port.compareTo(HIGHEST) > 0) {
            return refused(file + " names no valid " + PORT);
        }
        return person.equals(login) ? new PersonsClientPort(port.intValueExact(), null) : NONE;
    }

    /**
     * The members the daemon's {@code Node} answers for it.
     *
     * @return The port or why it is refused, and nothing when there is neither.
     */
    public Map<String, Object> json() {
        final Map<String, Object> json = new LinkedHashMap<>();
        if (port != null) {
            json.put("matrixPort", port);
        }
        if (refused != null) {
            json.put("matrixPortRefused", refused);
        }
        return json;
    }

    private static PersonsClientPort refused(final String why) {
        return new PersonsClientPort(null, why);
    }
}
