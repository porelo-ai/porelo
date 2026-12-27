package org.fuin.porelo.app.identity;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.LockSupport;
import org.fuin.porelo.core.process.Command;
import org.jspecify.annotations.Nullable;

/**
 * A stand-in {@code keepassxc-cli} that runs wherever Java does, so on Windows too: it notes each
 * call with the password it was given and keeps each attachment it could read.
 */
final class KeePassXcJavaStandIn {

    private final Path dir;

    /** The attachment or the call it refuses, or {@code silent} and the call that reads nothing. */
    private final String refuses;

    /** Whether a call was started while the one before it still ran. */
    boolean overlapped;

    /** The commands started, as Porelo made them. */
    final List<Command> started = new ArrayList<>();

    private @Nullable Process last;

    KeePassXcJavaStandIn(final Path dir, final String refuses) {
        this.dir = dir;
        this.refuses = refuses;
    }

    /** Starts the stand-in in place of the program named, all else as given. */
    Process start(final Command command) throws IOException {
        started.add(command);
        overlapped |= last != null && last.isAlive();
        final List<String> words =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                KeePassXcJavaStandIn.class.getName(),
                                dir.toString(),
                                refuses));
        words.addAll(command.arguments().subList(1, command.arguments().size()));
        final ProcessBuilder builder =
                new ProcessBuilder(words).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        builder.environment().putAll(command.environment());
        last = builder.start();
        return last;
    }

    /** The program started last. */
    Process last() {
        return Objects.requireNonNull(last, "one was started");
    }

    /** Each call: its first word, and the password it read. */
    List<String> calls() throws IOException {
        final Path file = dir.resolve("calls");
        return Files.exists(file) ? Files.readAllLines(file) : List.of();
    }

    /** An attachment as it was read. */
    byte[] attachment(final String name) throws IOException {
        return Files.readAllBytes(dir.resolve("attachment-" + name));
    }

    boolean took(final String name) {
        return Files.exists(dir.resolve("attachment-" + name));
    }

    /** The program: its folder, what it refuses, then what {@code keepassxc-cli} is given. */
    public static void main(final String[] args) throws IOException {
        final Path dir = Path.of(args[0]);
        final String verb = args[2];
        if (args[1].equals("silent " + verb)) {
            // Longer than a test waits, and never for good.
            LockSupport.parkNanos(Duration.ofSeconds(40).toNanos());
            System.exit(1);
        }
        final String password =
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))
                        .readLine();
        Files.writeString(
                dir.resolve("calls"),
                verb + " " + password + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        if (verb.equals("attachment-import")) {
            final String name = args[6];
            try (FileInputStream given = new FileInputStream(args[7])) {
                final byte[] read = given.readAllBytes();
                if (read.length == 0 || name.equals(args[1])) {
                    System.exit(1);
                }
                Files.write(dir.resolve("attachment-" + name), read);
            }
        } else if (verb.equals(args[1])) {
            System.exit(1);
        } else if (verb.equals("rm")) {
            System.out.println("Successfully recycled entry " + args[4] + ".");
        }
    }
}
