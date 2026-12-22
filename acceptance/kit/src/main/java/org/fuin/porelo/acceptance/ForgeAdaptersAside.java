package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.machines.Ssh;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/**
 * Sets the account's forge adapters other than the stub forge aside for one scenario, and puts them
 * back after it, so that what the scenario reads of the forges is the stub forge's alone, on an
 * account that holds real forge adapters too.
 *
 * <p>Only directories under the account's own adapter directory are moved, into a folder beside it,
 * and each goes back to the name it had. A forge adapter that is packaged cannot be set aside, so
 * the set-aside refuses before it moves anything; the putting back refuses to overwrite what stands
 * at an adapter's name by then, and leaves that one in the folder, which it names.
 *
 * <p>Scenarios on one account run one at a time, which the set-aside relies on: no other scenario
 * reads or changes the account's adapters while they are aside.
 *
 * <p>The commands use GNU tools ({@code mv -T}, {@code stat -c}), as on the test machines.
 */
final class ForgeAdaptersAside {

    /** The adapter the scenarios drive, which stays. */
    static final String STUB = "stub-forge";

    /**
     * Sets {@code a} to the account's own adapter directory, by the rule Porelo finds it by: {@code
     * XDG_DATA_HOME} only when it is an absolute path, else {@code ~/.local/share}.
     */
    static final String ACCOUNT =
            "d=${XDG_DATA_HOME-}; case \"$d\" in /*) ;; *) d=$HOME/.local/share ;; esac;"
                    + " a=\"$d/porelo/adapters\"";

    /** What the set-aside prints before the folder it made, so a banner line is no folder. */
    static final String MARKER = "ASIDE:";

    /** The services that make an adapter a forge's, as Porelo reads its describe. */
    private static final Set<String> FORGE_SERVICES = Set.of("review", "build");

    /** An adapter's name, as Porelo accepts one; nothing else reaches a command. */
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,62}");

    private final ForgeStub.Script script;

    private final String packaged;

    /** The folder the adapters were moved into, or {@code null} while none was made. */
    private @Nullable String folder;

    /**
     * Creates the helper over a scenario's connection, for the packaged adapters where Porelo
     * looks.
     *
     * @param script What runs a command on the machine.
     */
    ForgeAdaptersAside(ForgeStub.Script script) {
        this(script, AdapterDirectory.PACKAGED.toString());
    }

    /**
     * Creates the helper over a scenario's connection.
     *
     * @param script What runs a command on the machine.
     * @param packaged Where the packaged adapters lie on the machine.
     */
    ForgeAdaptersAside(ForgeStub.Script script, String packaged) {
        this.script = Objects.requireNonNull(script, "script");
        this.packaged = Objects.requireNonNull(packaged, "packaged");
    }

    /**
     * Moves every forge adapter {@code porelo forge list} names, but the stub forge, out of the
     * account's adapter directory.
     *
     * @return The adapters set aside, in the listing's order.
     * @throws IOException If the machine cannot be reached.
     * @throws AssertionError When the listing cannot be read, a forge adapter other than the stub
     *     is packaged or not the account's own, or a move fails.
     */
    List<String> setAside() throws IOException {
        if (folder != null) {
            throw new AssertionError("the forge adapters are set aside already, in " + folder);
        }
        final Ssh.Output listed = script.run("porelo forge list --json");
        if (listed.status() != 0) {
            throw new AssertionError("porelo forge list --json failed:\n" + listed.all());
        }
        final List<String> names = others(listed.out());
        if (names.isEmpty()) {
            return names;
        }
        final Ssh.Output moved = script.run(setAsideCommand(names, packaged));
        // Kept even when a move failed, so what did move is put back.
        moved.out()
                .lines()
                .filter(line -> line.startsWith(MARKER))
                .findFirst()
                .ifPresent(line -> folder = line.substring(MARKER.length()));
        if (moved.status() != 0) {
            throw new AssertionError(
                    "the account's forge adapters "
                            + names
                            + " could not be set aside"
                            + (folder == null ? "" : "; what moved is in " + folder)
                            + ":\n"
                            + moved.all());
        }
        if (folder == null) {
            throw new AssertionError(
                    "setting the account's forge adapters "
                            + names
                            + " aside named no folder they went to:\n"
                            + moved.all());
        }
        return names;
    }

    /**
     * Puts back what {@link #setAside()} moved, refusing to overwrite an adapter that stands at its
     * name by then; does nothing when nothing was set aside.
     *
     * @throws IOException If the machine cannot be reached; the adapters stay in the folder named.
     * @throws AssertionError When an adapter could not be put back; it stays in the folder named.
     */
    void restore() throws IOException {
        final String from = folder;
        if (from == null) {
            return;
        }
        final Ssh.Output back;
        try {
            back = script.run(restoreCommand(from));
        } catch (IOException ex) {
            throw new IOException(
                    "the forge adapters set aside in "
                            + from
                            + " could not be put back, since the machine could not be reached;"
                            + " they must be put back by hand",
                    ex);
        }
        if (back.status() == 0) {
            folder = null;
        } else {
            throw new AssertionError(
                    "the forge adapters set aside in "
                            + from
                            + " could not all be put back into the account's adapter directory;"
                            + " what is left there must be put back by hand:\n"
                            + back.all());
        }
    }

    /**
     * Picks the forge adapters to set aside from {@code porelo forge list --json}: every one that
     * is not built in and not the stub, and that serves a review or a build or was refused, since a
     * refused one may serve anything.
     *
     * @param listing The listing's JSON.
     * @return Their names, in the listing's order.
     * @throws AssertionError When the listing is not one, or names an adapter by no name.
     */
    static List<String> others(String listing) {
        if (!(Json.parse(listing) instanceof Map<?, ?> document)
                || !(document.get("adapters") instanceof List<?> adapters)) {
            throw new AssertionError("porelo forge list --json listed no adapters:\n" + listing);
        }
        final List<String> names = new ArrayList<>();
        for (final Object each : adapters) {
            if (!(each instanceof Map<?, ?> adapter)
                    || !(adapter.get("adapter") instanceof String name)) {
                throw new AssertionError("porelo forge list --json listed " + each);
            }
            if (Boolean.TRUE.equals(adapter.get("builtIn"))
                    || STUB.equals(name)
                    || !servesForge(adapter)) {
                continue;
            }
            if (!NAME.matcher(name).matches()) {
                throw new AssertionError("porelo forge list --json named an adapter " + name);
            }
            names.add(name);
        }
        return List.copyOf(names);
    }

    private static boolean servesForge(Map<?, ?> adapter) {
        if (adapter.get("refused") != null
                || !(adapter.get("description") instanceof Map<?, ?> description)) {
            return true;
        }
        if (description.get("services") instanceof List<?> services) {
            for (final Object service : services) {
                if (service instanceof Map<?, ?> one
                        && FORGE_SERVICES.contains(String.valueOf(one.get("name")))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Builds the command that checks every adapter first, then makes a folder beside the account's
     * adapter directory, prints it and moves each adapter into it.
     *
     * @param names The adapters, each a valid name.
     * @param packaged Where the packaged adapters lie.
     * @return The command; it prints {@link #MARKER} and the folder once the folder is made.
     */
    static String setAsideCommand(List<String> names, String packaged) {
        final StringBuilder list = new StringBuilder();
        for (final String name : names) {
            list.append(' ').append(Shell.quote(name));
        }
        return "set -e; "
                + ACCOUNT
                + "; p="
                + Shell.quote(packaged)
                + "; if [ -L \"$a\" ]; then echo \"the account's adapter directory $a is a"
                + " symbolic link, which a scenario does not move adapters out of\" >&2; exit 3; fi;"
                + " for o in \"$a\".aside.*; do if [ -e \"$o\" ] || [ -L \"$o\" ]; then echo"
                + " \"$o is left from an earlier run's set-aside: put its adapters back by hand"
                + " first\" >&2; exit 3; fi; done; for n in"
                + list
                + "; do if [ -e \"$p/$n\" ] || [ -L \"$p/$n\" ]; then echo \"the forge adapter"
                + " $n is packaged in $p, which a scenario cannot set aside\" >&2; exit 3; fi;"
                + " if [ -L \"$a/$n\" ] || [ ! -d \"$a/$n\" ]; then echo \"the forge adapter $n"
                + " is no directory of the account's own in $a\" >&2; exit 3; fi; done;"
                + " f=$(mktemp -d \"$a.aside.XXXXXX\");"
                // A move to another file system would copy, not rename, and could stop half done.
                + " if [ \"$(stat -c %d -- \"$f\")\" != \"$(stat -c %d -- \"$a\")\" ]; then"
                + " rmdir -- \"$f\"; echo \"$f lies on another file system than $a\" >&2; exit 3;"
                + " fi; echo \""
                + MARKER
                + "$f\"; for n in"
                + list
                + "; do mv -T -- \"$a/$n\" \"$f/$n\"; done";
    }

    /**
     * Builds the command that moves each adapter in the folder back to its name in the account's
     * adapter directory, leaving one whose name is taken by then, and removes the folder once it is
     * empty.
     *
     * @param folder The folder.
     * @return The command; it exits non-zero when anything stays in the folder.
     */
    static String restoreCommand(String folder) {
        return ACCOUNT
                + "; f="
                + Shell.quote(folder)
                + "; [ -d \"$f\" ] || { echo \"the folder $f the forge adapters were set aside in"
                + " is gone\" >&2; exit 3; }; mkdir -p -- \"$a\" || exit 3; s=0; for p in \"$f\"/*;"
                + " do { [ -e \"$p\" ] || [ -L \"$p\" ]; } || continue; n=${p##*/};"
                + " if [ -e \"$a/$n\" ] || [ -L \"$a/$n\" ]; then echo \"$a/$n is there again, so"
                + " the one set aside stays in $f\" >&2; s=3; continue; fi;"
                + " mv -T -- \"$p\" \"$a/$n\" || s=3; done;"
                + " if [ \"$s\" = 0 ]; then rmdir -- \"$f\" || s=3; fi; exit \"$s\"";
    }
}
