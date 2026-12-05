package org.fuin.porelo.wire.machines;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.jspecify.annotations.Nullable;

/**
 * The machine list the window keeps in {@code frontend.json} ({@code $XDG_CONFIG_HOME/porelo/}, on
 * Windows {@code %APPDATA%\porelo\}): its {@code machines} array and the {@code machinesVersion}
 * beside it.
 *
 * <p>The list is the window's own; every other program only reads it, and only these two fields of
 * the file. {@link #SCHEMA} states the form, and {@link #CASES} the documents a reader in another
 * language is held to: each good one with what it reads to, each bad one with the words its refusal
 * names. A file without {@code machinesVersion} holds version 1, the form the window has always
 * written; a later incompatible form raises it, and a reader refuses a version it does not know
 * rather than guess. A field an entry carries beyond those of {@link Machine} is ignored, so an
 * optional field needs no new version.
 *
 * @param version The list's version.
 * @param machines Its entries, in the file's order.
 */
public record MachineList(int version, List<Machine> machines) {

    /** The one version this reader knows. */
    public static final int VERSION = 1;

    /** The JSON Schema of version 1, a resource beside this class. */
    public static final String SCHEMA = "machines-1.schema.json";

    /** The published good and bad documents, a resource beside this class. */
    public static final String CASES = "machines-1-cases.json";

    /**
     * Copies the list; a list of a version this program does not know cannot be made.
     *
     * @param version The version, {@link #VERSION}.
     * @param machines The entries.
     * @throws MachineListException If the version is another.
     */
    public MachineList {
        if (version != VERSION) {
            throw new MachineListException(
                    "a machine list of version "
                            + version
                            + " cannot be made; this program knows version "
                            + VERSION);
        }
        machines = List.copyOf(machines);
    }

    /**
     * Reads the machine list of a whole {@code frontend.json}.
     *
     * @param frontendJson The file's text.
     * @return The list; empty when the file names no machines.
     * @throws MachineListException If the file is not JSON, its version is not one this reader
     *     knows, or its list or an entry is not of the documented form.
     */
    public static MachineList read(final String frontendJson) {
        final Object document;
        try {
            document = Json.parse(frontendJson);
        } catch (final JsonException e) {
            throw new MachineListException("frontend.json is not JSON: " + e.getMessage());
        }
        if (!(document instanceof Map<?, ?> file)) {
            throw new MachineListException("frontend.json does not hold an object");
        }
        final int version =
                file.containsKey("machinesVersion")
                        ? version(file.get("machinesVersion"))
                        : VERSION;
        if (!file.containsKey("machines")) {
            return new MachineList(version, List.of());
        }
        final Object list = file.get("machines");
        if (!(list instanceof List<?> entries)) {
            throw new MachineListException("machines in frontend.json is not a list");
        }
        final List<Machine> machines = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            machines.add(machine(i, entries.get(i)));
        }
        return new MachineList(version, machines);
    }

    private static int version(final @Nullable Object value) {
        if (value instanceof Double number && number == VERSION) {
            return VERSION;
        }
        throw new MachineListException(
                "machinesVersion "
                        + Json.write(value)
                        + " in frontend.json is not one this program reads; it reads version "
                        + VERSION);
    }

    private static Machine machine(final int index, final @Nullable Object entry) {
        if (!(entry instanceof Map<?, ?> fields)) {
            throw new MachineListException(
                    "machine " + (index + 1) + " in frontend.json is not an object");
        }
        final String name = text(index, fields, "name");
        if (name == null || name.isEmpty()) {
            throw new MachineListException(
                    "machine " + (index + 1) + " in frontend.json has no name");
        }
        return new Machine(
                name,
                text(index, fields, "kind"),
                text(index, fields, "socket"),
                text(index, fields, "host"),
                text(index, fields, "remoteSocket"),
                text(index, fields, "distribution"));
    }

    private static @Nullable String text(
            final int index, final Map<?, ?> fields, final String field) {
        final Object value = fields.get(field);
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new MachineListException(
                field + " of machine " + (index + 1) + " in frontend.json is not text");
    }
}
