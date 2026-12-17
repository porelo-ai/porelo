package org.fuin.porelo.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.VarlinkContract.Array;
import org.fuin.porelo.app.VarlinkContract.Dictionary;
import org.fuin.porelo.app.VarlinkContract.EnumType;
import org.fuin.porelo.app.VarlinkContract.OptionalType;
import org.fuin.porelo.app.VarlinkContract.Struct;
import org.fuin.porelo.app.VarlinkContract.Type;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/** Classifies IDL changes and refuses versions that cannot carry them. Test code only. */
final class ContractCompatibility {

    private ContractCompatibility() {}

    /**
     * A contract as last released, or seeded from the tree before its first release: the version,
     * the function table and the IDL. The first line is {@code # baseline-version: M.m released} or
     * {@code ... seeded}; each following {@code # function: <name> mandatory|optional <sinceMinor>
     * <Method,...>} line holds one function of the table.
     */
    record Baseline(
            int major, int minor, boolean released, List<Function> functions, VarlinkContract idl) {
        private static final Pattern HEADER =
                Pattern.compile("# baseline-version: ([1-9][0-9]*)\\.([0-9]+) (released|seeded)");
        private static final Pattern FUNCTION =
                Pattern.compile(
                        "# function: ([a-z][a-z0-9-]*) (mandatory|optional) ([0-9]+)"
                                + " ([A-Z][A-Za-z0-9]*(?:,[A-Z][A-Za-z0-9]*)*)");
        private static final Pattern INTERFACE = Pattern.compile("(.+[^0-9])([1-9][0-9]*)");

        Baseline {
            functions = List.copyOf(functions);
        }

        static Baseline read(String source) {
            final List<String> lines = source.lines().toList();
            if (lines.isEmpty()) {
                throw new IllegalArgumentException("Missing baseline-version header");
            }
            final Matcher header = HEADER.matcher(lines.getFirst());
            if (!header.matches()) {
                throw new IllegalArgumentException(
                        "Invalid baseline-version header: " + lines.getFirst());
            }
            final List<Function> functions = new ArrayList<>();
            for (final String line : lines.subList(1, lines.size())) {
                if (!line.startsWith("# function:")) {
                    break;
                }
                final Matcher function = FUNCTION.matcher(line);
                if (!function.matches()) {
                    throw new IllegalArgumentException("Invalid baseline function line: " + line);
                }
                final String[] methods = function.group(4).split(",");
                final int since = Integer.parseInt(function.group(3));
                functions.add(
                        new Function(
                                function.group(1),
                                "mandatory".equals(function.group(2)),
                                since,
                                List.of(methods)));
            }
            if (functions.isEmpty()) {
                throw new IllegalArgumentException("The baseline names no function line");
            }
            try {
                final int major = Integer.parseInt(header.group(1));
                final int minor = Integer.parseInt(header.group(2));
                final VarlinkContract idl = VarlinkContract.read(source);
                final Matcher name = INTERFACE.matcher(idl.name());
                if (!name.matches() || Integer.parseInt(name.group(2)) != major) {
                    throw new IllegalArgumentException(
                            "The baseline header major "
                                    + major
                                    + " disagrees with interface "
                                    + idl.name());
                }
                return new Baseline(
                        major, minor, "released".equals(header.group(3)), functions, idl);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid baseline version number", ex);
            }
        }
    }

    private enum Kind {
        BREAKING,
        ADDITIVE
    }

    private record Change(Kind kind, String description) {}

    static void verify(
            Baseline baseline, String filename, String source, ServiceContract contract) {
        final VarlinkContract current = VarlinkContract.read(source);
        final List<String> violations = new ArrayList<>();
        final String expected = contract.varlinkInterface();
        if (!filename.equals(expected + ".varlink")) {
            violations.add("filename " + filename + " must be " + expected + ".varlink");
        }
        if (!current.name().equals(expected)) {
            violations.add("interface " + current.name() + " must be " + expected);
        }
        final String releasedInterface =
                "org.fuin.porelo." + contract.contract() + baseline.major();
        if (!baseline.idl().name().equals(releasedInterface)) {
            violations.add(
                    "baseline interface "
                            + baseline.idl().name()
                            + " must be "
                            + releasedInterface);
        }
        if (contract.version() < baseline.major()
                || contract.version() == baseline.major() && contract.minor() < baseline.minor()) {
            violations.add(
                    "version "
                            + contract.versionText()
                            + " is below baseline version "
                            + baseline.major()
                            + "."
                            + baseline.minor());
        }
        for (final Change change : changes(baseline, current, contract, violations)) {
            if (contract.version() == baseline.major()) {
                if (change.kind() == Kind.BREAKING) {
                    violations.add(
                            change.description() + "; raise the major above " + baseline.major());
                } else if (contract.minor() <= baseline.minor()) {
                    violations.add(
                            change.description() + "; raise the minor above " + baseline.minor());
                }
            }
        }
        if (!violations.isEmpty()) {
            throw new AssertionError(
                    filename
                            + " ("
                            + contract.versionText()
                            + "):\n"
                            + String.join("\n", violations));
        }
    }

    private static List<Change> changes(
            Baseline baseline,
            VarlinkContract current,
            ServiceContract contract,
            List<String> violations) {
        final List<Change> changes = new ArrayList<>();
        baseline.idl()
                .methods()
                .forEach(
                        (name, method) -> {
                            final VarlinkContract.Method replacement = current.methods().get(name);
                            if (replacement == null) {
                                changes.add(
                                        new Change(Kind.BREAKING, "method " + name + ": removed"));
                            } else {
                                compare(
                                        "method " + name + " request",
                                        method.request(),
                                        replacement.request(),
                                        changes);
                                compare(
                                        "method " + name + " reply",
                                        method.reply(),
                                        replacement.reply(),
                                        changes);
                            }
                        });
        current.methods()
                .forEach(
                        (name, method) -> {
                            final List<Function> functions =
                                    contract.functions().stream()
                                            .filter(function -> function.methods().contains(name))
                                            .toList();
                            if (functions.isEmpty()) {
                                violations.add(
                                        "method "
                                                + name
                                                + ": no function in ServiceContract "
                                                + contract.contract());
                            }
                            if (!baseline.idl().methods().containsKey(name)) {
                                for (final Function function : functions) {
                                    addedMethod(name, function, baseline.minor(), changes);
                                }
                            }
                        });
        functions(baseline, contract, changes);
        declarations("type", baseline.idl().types(), current.types(), changes);
        declarations("error", baseline.idl().errors(), current.errors(), changes);
        return List.copyOf(changes);
    }

    /**
     * The function table's changes: an adapter of the baseline version describes its functions by
     * these names, minors and methods, so only making a mandatory function optional keeps it
     * served.
     */
    private static void functions(
            Baseline baseline, ServiceContract contract, List<Change> changes) {
        for (final Function before : baseline.functions()) {
            final String path = "function " + before.name() + ": ";
            final Function after = contract.function(before.name()).orElse(null);
            if (after == null) {
                changes.add(new Change(Kind.BREAKING, path + "removed or renamed"));
                continue;
            }
            if (!before.mandatory() && after.mandatory()) {
                changes.add(new Change(Kind.BREAKING, path + "made mandatory"));
            } else if (before.mandatory() && !after.mandatory()) {
                changes.add(new Change(Kind.ADDITIVE, path + "made optional"));
            }
            if (before.sinceMinor() != after.sinceMinor()) {
                changes.add(
                        new Change(
                                Kind.BREAKING,
                                path
                                        + "sinceMinor changed from "
                                        + before.sinceMinor()
                                        + " to "
                                        + after.sinceMinor()));
            }
            if (!Set.copyOf(before.methods()).equals(Set.copyOf(after.methods()))) {
                changes.add(
                        new Change(
                                Kind.BREAKING,
                                path
                                        + "methods changed from "
                                        + before.methods()
                                        + " to "
                                        + after.methods()));
            }
        }
    }

    private static void addedMethod(
            String method, Function function, int releasedMinor, List<Change> changes) {
        final String path = "method " + method + ": ";
        if (function.mandatory()) {
            changes.add(
                    new Change(
                            Kind.BREAKING,
                            path + "mandatory function " + function.name() + " added"));
        } else if (function.sinceMinor() <= releasedMinor) {
            // An older adapter can already advertise this function without serving the new method.
            changes.add(
                    new Change(
                            Kind.BREAKING,
                            path
                                    + "optional function "
                                    + function.name()
                                    + " added or extended with sinceMinor "
                                    + function.sinceMinor()
                                    + " at released minor "
                                    + releasedMinor
                                    + "; for a new optional function raise the minor and set"
                                    + " sinceMinor above "
                                    + releasedMinor
                                    + "; an existing function cannot gain methods"));
        } else {
            changes.add(
                    new Change(
                            Kind.ADDITIVE,
                            path + "optional function " + function.name() + " added"));
        }
    }

    private static <T extends Type> void declarations(
            String kind, Map<String, T> before, Map<String, T> after, List<Change> changes) {
        before.forEach(
                (name, type) -> {
                    final T replacement = after.get(name);
                    if (replacement == null) {
                        changes.add(new Change(Kind.BREAKING, kind + " " + name + ": removed"));
                    } else {
                        compare(kind + " " + name, type, replacement, changes);
                    }
                });
        after.keySet().stream()
                .filter(name -> !before.containsKey(name))
                .forEach(
                        name ->
                                changes.add(
                                        new Change(Kind.ADDITIVE, kind + " " + name + ": added")));
    }

    private static void compare(String path, Type before, Type after, List<Change> changes) {
        if (before.equals(after)) {
            return;
        }
        if (before instanceof OptionalType oldOptional) {
            if (after instanceof OptionalType newOptional) {
                compare(path, oldOptional.value(), newOptional.value(), changes);
            } else {
                changes.add(new Change(Kind.BREAKING, path + ": optional made mandatory"));
                compare(path, oldOptional.value(), after, changes);
            }
        } else if (after instanceof OptionalType optional) {
            changes.add(new Change(Kind.BREAKING, path + ": mandatory made optional"));
            compare(path, before, optional.value(), changes);
        } else if (before instanceof Struct oldStruct && after instanceof Struct newStruct) {
            fields(path, oldStruct, newStruct, changes);
        } else if (before instanceof Array oldArray && after instanceof Array newArray) {
            compare(path + "[]", oldArray.value(), newArray.value(), changes);
        } else if (before instanceof Dictionary oldMap && after instanceof Dictionary newMap) {
            compare(path + "[string]", oldMap.value(), newMap.value(), changes);
        } else if (before instanceof EnumType oldEnum && after instanceof EnumType newEnum) {
            oldEnum.values().stream()
                    .filter(value -> !newEnum.values().contains(value))
                    .forEach(
                            value ->
                                    changes.add(
                                            new Change(
                                                    Kind.BREAKING,
                                                    path + ": enum value " + value + " removed")));
            newEnum.values().stream()
                    .filter(value -> !oldEnum.values().contains(value))
                    .forEach(
                            value ->
                                    changes.add(
                                            new Change(
                                                    Kind.BREAKING,
                                                    path
                                                            + ": type changed: enum value "
                                                            + value
                                                            + " added")));
        } else {
            changes.add(
                    new Change(
                            Kind.BREAKING,
                            path
                                    + ": type changed from "
                                    + VarlinkContract.spelling(before)
                                    + " to "
                                    + VarlinkContract.spelling(after)));
        }
    }

    private static void fields(String path, Struct before, Struct after, List<Change> changes) {
        before.fields()
                .forEach(
                        (name, type) -> {
                            final Type replacement = after.fields().get(name);
                            if (replacement == null) {
                                changes.add(
                                        new Change(
                                                Kind.BREAKING,
                                                path + "." + name + ": field removed"));
                            } else {
                                compare(path + "." + name, type, replacement, changes);
                            }
                        });
        after.fields()
                .forEach(
                        (name, type) -> {
                            if (!before.fields().containsKey(name)) {
                                final boolean optional = type instanceof OptionalType;
                                changes.add(
                                        new Change(
                                                optional ? Kind.ADDITIVE : Kind.BREAKING,
                                                path
                                                        + "."
                                                        + name
                                                        + ": "
                                                        + (optional ? "optional" : "mandatory")
                                                        + " field added"));
                            }
                        });
    }
}
