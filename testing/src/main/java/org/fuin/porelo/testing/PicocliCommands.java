package org.fuin.porelo.testing;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParseResult;

/**
 * A module's picocli commands as its native test reads them.
 *
 * <p>{@link #help(Object)} and {@link #parse(Object, String...)} do what {@code porelo <command>
 * --help} does and so runs in an image too; {@link #declaredIn(Path)} and {@link
 * #registeredIn(Path)} read the module's build output and run on the JVM only.
 */
public final class PicocliCommands {

    private static final Pattern TYPE = Pattern.compile("\"type\"\\s*:\\s*\"([^\"]+)\"");

    private PicocliCommands() {}

    /**
     * Builds a command's model, parses {@code --help} against it and renders its usage, which reads
     * every option, parameter and subcommand reflectively.
     *
     * <p>A command without a help option, a hidden one, parses no arguments, since its required
     * options would refuse an empty line; its model and usage are still built.
     *
     * @param command Command class, created by picocli's default factory, or a command the command
     *     line's assembly creates itself.
     * @return The usage text.
     */
    public static String help(Object command) {
        final CommandLine line = new CommandLine(command);
        if (line.getCommandSpec().options().stream().anyMatch(option -> option.usageHelp())) {
            final ParseResult parsed = line.parseArgs("--help");
            if (!parsed.isUsageHelpRequested()) {
                throw new IllegalStateException(name(command) + " did not take --help");
            }
        }
        return line.getUsageMessage();
    }

    /**
     * Parses a command line against a command, as the binary does before it runs one; an argument
     * group is created then, which no {@code --help} reaches.
     *
     * @param command Command class or command.
     * @param args The arguments, harmless ones: nothing runs.
     * @return The arguments picocli matched, as the command line gave them.
     */
    public static List<String> parse(Object command, String... args) {
        return new CommandLine(command).parseArgs(args).originalArgs();
    }

    /**
     * Names a command's class.
     *
     * @param command Command class or command.
     * @return Its binary class name.
     */
    public static String name(Object command) {
        return command instanceof Class<?> type ? type.getName() : command.getClass().getName();
    }

    /**
     * Names the classes under a module's class directory that carry {@link Command}.
     *
     * @param classes The module's {@code target/classes}.
     * @return Binary class names, sorted.
     * @throws IOException When the directory cannot be read.
     */
    public static List<String> declaredIn(Path classes) throws IOException {
        final List<String> commands = new ArrayList<>();
        for (final String name : classNames(classes)) {
            final Class<?> type;
            try {
                type = Class.forName(name, false, Thread.currentThread().getContextClassLoader());
            } catch (ClassNotFoundException ex) {
                throw new IllegalStateException("Not on the test class path: " + name, ex);
            }
            if (type.isAnnotationPresent(Command.class)) {
                commands.add(name);
            }
        }
        return commands;
    }

    /**
     * Names the types a reachability metadata file registers.
     *
     * @param metadata The module's {@code reachability-metadata.json}.
     * @return Type names in file order.
     * @throws IOException When the file cannot be read.
     */
    public static List<String> registeredIn(Path metadata) throws IOException {
        final List<String> types = new ArrayList<>();
        final Matcher matcher = TYPE.matcher(Files.readString(metadata));
        while (matcher.find()) {
            types.add(matcher.group(1));
        }
        return types;
    }

    /**
     * Names the fields picocli reads or writes reflectively - its options, parameters, spec,
     * mixins, groups and parent command - that a metadata file does not register for their class,
     * so an image would refuse the command before parsing it.
     *
     * @param metadata The module's {@code reachability-metadata.json}.
     * @param commands The command classes, each with its superclasses.
     * @return {@code Class.field} for each field left out, sorted.
     * @throws IOException When the file cannot be read.
     */
    public static List<String> unregisteredFields(Path metadata, List<Class<?>> commands)
            throws IOException {
        final Map<String, Set<String>> registered = new HashMap<>();
        if (Json.parse(Files.readString(metadata)) instanceof Map<?, ?> root
                && root.get("reflection") instanceof List<?> entries) {
            for (final Object entry : entries) {
                if (entry instanceof Map<?, ?> type && type.get("type") instanceof String name) {
                    final Set<String> fields =
                            registered.computeIfAbsent(name, key -> new TreeSet<>());
                    if (type.get("fields") instanceof List<?> listed) {
                        for (final Object field : listed) {
                            if (field instanceof Map<?, ?> named
                                    && named.get("name") instanceof String fieldName) {
                                fields.add(fieldName);
                            }
                        }
                    }
                }
            }
        }
        final Set<String> missing = new TreeSet<>();
        for (final Class<?> command : commands) {
            for (Class<?> type = command;
                    type != null && type != Object.class;
                    type = type.getSuperclass()) {
                for (final Field field : type.getDeclaredFields()) {
                    if (readByPicocli(field)
                            && !registered
                                    .getOrDefault(type.getName(), Set.of())
                                    .contains(field.getName())) {
                        missing.add(type.getName() + "." + field.getName());
                    }
                }
            }
        }
        return List.copyOf(missing);
    }

    private static boolean readByPicocli(final Field field) {
        return field.isAnnotationPresent(CommandLine.Option.class)
                || field.isAnnotationPresent(CommandLine.Parameters.class)
                || field.isAnnotationPresent(CommandLine.Spec.class)
                || field.isAnnotationPresent(CommandLine.Mixin.class)
                || field.isAnnotationPresent(CommandLine.ArgGroup.class)
                || field.isAnnotationPresent(CommandLine.ParentCommand.class)
                || field.isAnnotationPresent(CommandLine.Unmatched.class);
    }

    /**
     * Names every class under a class directory.
     *
     * @param classes A class directory.
     * @return Binary class names, sorted.
     * @throws IOException When the directory cannot be read.
     */
    public static List<String> classNames(Path classes) throws IOException {
        try (Stream<Path> files = Files.walk(classes)) {
            return files.filter(file -> file.toString().endsWith(".class"))
                    .map(file -> classes.relativize(file).toString())
                    .map(path -> path.substring(0, path.length() - ".class".length()))
                    .map(path -> path.replace('/', '.'))
                    .filter(name -> !name.endsWith("package-info"))
                    .sorted()
                    .toList();
        }
    }
}
