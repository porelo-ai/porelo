package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.testsupport.NoAccount;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * Every field picocli fills in is registered for the native executable. Harm: the JVM reads any
 * field, so a forgotten one passes every other test, and the installed program stops at its first
 * command.
 */
class CommandFieldsRegisteredTest {

    @Test
    void everyFieldPicocliFillsIsRegistered() throws IOException {
        final Set<String> filled = new TreeSet<>();
        commands(PoreloCli.commandLine(NoAccount.context()), filled);

        assertThat(filled)
                .as("the fields of the commands, an option group's among them")
                .contains(
                        "org.fuin.porelo.app.task.TaskRunCommand#grantOptions",
                        "org.fuin.porelo.app.task.GrantOptions#tools");
        assertThat(missing(filled, registered())).as("fields no metadata file names").isEmpty();
    }

    @Test
    void aFieldAndAGroupNobodyRegisteredAreFound() {
        final Set<String> filled = new TreeSet<>();
        commands(new CommandLine(new Planted()), filled);

        assertThat(missing(filled, Map.of(Planted.class.getName(), Set.of("known"))))
                .containsExactlyInAnyOrder(
                        Planted.class.getName() + "#group",
                        Planted.class.getName() + "#unknown",
                        Group.class.getName() + "#inside");
    }

    @CommandLine.Command(name = "planted")
    static final class Planted implements Runnable {

        @CommandLine.Option(names = "--known")
        private boolean known;

        @CommandLine.Option(names = "--unknown")
        private boolean unknown;

        @CommandLine.Mixin private final Group group = new Group();

        @Override
        public void run() {
            // Only its fields are read.
        }
    }

    static final class Group {

        @CommandLine.Option(names = "--inside")
        private boolean inside;
    }

    private static List<String> missing(
            final Set<String> filled, final Map<String, Set<String>> registered) {
        final List<String> missing = new ArrayList<>();
        for (final String each : filled) {
            final String[] field = each.split("#", 2);
            if (!registered.getOrDefault(field[0], Set.of()).contains(field[1])) {
                missing.add(each);
            }
        }
        return missing;
    }

    private static void commands(final CommandLine command, final Set<String> filled) {
        final Object user = command.getCommandSpec().userObject();
        if (user != null) {
            fields(user.getClass(), filled, new HashSet<>());
        }
        command.getSubcommands().values().forEach(each -> commands(each, filled));
    }

    /** The fields of a class picocli fills, with those of its parents and of its option groups. */
    private static void fields(
            final Class<?> type, final Set<String> filled, final Set<Class<?>> seen) {
        for (Class<?> each = type;
                each != null && each.getName().startsWith("org.fuin.porelo.") && seen.add(each);
                each = each.getSuperclass()) {
            for (final Field field : each.getDeclaredFields()) {
                if (Arrays.stream(field.getAnnotations())
                        .map(annotation -> annotation.annotationType().getEnclosingClass())
                        .noneMatch(CommandLine.class::equals)) {
                    continue;
                }
                filled.add(each.getName() + "#" + field.getName());
                if (field.isAnnotationPresent(CommandLine.Mixin.class)
                        || field.isAnnotationPresent(CommandLine.ArgGroup.class)) {
                    fields(field.getType(), filled, seen);
                }
            }
        }
    }

    /** What the metadata files of the modules beside this one register, by class. */
    private static Map<String, Set<String>> registered() throws IOException {
        final Map<String, Set<String>> registered = new HashMap<>();
        for (final Path file : metadataFiles()) {
            final Map<?, ?> document = (Map<?, ?>) Json.parse(Files.readString(file));
            if (!(document.get("reflection") instanceof List<?> entries)) {
                continue;
            }
            for (final Object entry : entries) {
                if (entry instanceof Map<?, ?> type
                        && type.get("type") instanceof String name
                        && type.get("fields") instanceof List<?> fields) {
                    for (final Object field : fields) {
                        registered
                                .computeIfAbsent(name, _ -> new HashSet<>())
                                .add((String) ((Map<?, ?>) field).get("name"));
                    }
                }
            }
        }
        assertThat(registered).as("classes with registered fields").hasSizeGreaterThan(100);
        return registered;
    }

    private static List<Path> metadataFiles() throws IOException {
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> modules = Files.list(Path.of("").toAbsolutePath().getParent())) {
            for (final Path module : modules.sorted().toList()) {
                final Path shipped = module.resolve("src/main/resources/META-INF/native-image");
                if (Files.isDirectory(shipped)) {
                    try (Stream<Path> all = Files.walk(shipped)) {
                        all.filter(each -> each.endsWith("reachability-metadata.json"))
                                .forEach(files::add);
                    }
                }
            }
        }
        return files;
    }
}
