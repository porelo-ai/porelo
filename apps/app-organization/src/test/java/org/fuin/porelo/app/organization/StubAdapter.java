package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The stub forge adapter as an executable of its own, started for each call as an installed one is,
 * answering from a file the test writes and recording each write it is asked for.
 */
final class StubAdapter {

    /** The token lent to it: a harmless marker. */
    static final String TOKEN = "marker";

    /** The forge's instance and the lent token. */
    static final ForgeAccess ACCESS = new ForgeAccess("https://forge.example/", TOKEN);

    private final Path directory;

    private final Path answers;

    private final Path executable;

    private int sockets;

    /**
     * Writes the executable into a folder of the test's.
     *
     * @param directory The folder.
     * @throws IOException When it cannot be written.
     */
    StubAdapter(final Path directory) throws IOException {
        this.directory = directory;
        this.answers = directory.resolve("answers.json");
        this.executable = directory.resolve(StubReader.FORGE);
        Files.writeString(
                executable,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
    }

    /**
     * Sets what the stub answers.
     *
     * @param answered The answers, as the stub reads them.
     * @throws IOException When they cannot be written.
     */
    void answers(final Map<String, Object> answered) throws IOException {
        Files.writeString(answers, Json.write(answered), StandardCharsets.UTF_8);
    }

    /**
     * Returns how the review service is started for one call.
     *
     * @return A new started adapter each time.
     */
    Supplier<InstalledReviewReader> reviews() {
        return reviews(address -> () -> {});
    }

    Supplier<InstalledReviewReader> reviews(final org.fuin.porelo.build.api.Lending lending) {
        return () ->
                new InstalledReviewReader(
                        StubReader.FORGE,
                        org.fuin.porelo.testing.Adapters.catalogOf(executable, StubReader.FORGE),
                        directory.resolve("r" + sockets++ + ".sock"),
                        lending);
    }

    /**
     * Returns how the administration service is started for one call.
     *
     * @return A new started adapter each time.
     */
    Supplier<InstalledAdminWriter> admin() {
        return admin(address -> () -> {});
    }

    Supplier<InstalledAdminWriter> admin(final org.fuin.porelo.build.api.Lending lending) {
        return () ->
                new InstalledAdminWriter(
                        StubReader.FORGE,
                        org.fuin.porelo.testing.Adapters.catalogOf(executable, StubReader.FORGE),
                        directory.resolve("a" + sockets++ + ".sock"),
                        LimitFactors.DEFAULT,
                        lending);
    }

    /**
     * Returns every write the stub was asked for, in order.
     *
     * @return One map each: the call, what it named and the account.
     * @throws IOException When the record cannot be read.
     */
    List<Map<String, Object>> calls() throws IOException {
        final Path file = directory.resolve(StubReader.CALLS);
        if (!Files.exists(file)) {
            return List.of();
        }
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank())
                .map(
                        line -> {
                            final Map<String, Object> each = new LinkedHashMap<>();
                            ((Map<?, ?>) Json.parseExact(line))
                                    .forEach((key, value) -> each.put(String.valueOf(key), value));
                            return each;
                        })
                .toList();
    }

    /**
     * Returns what the stub recorded, as written.
     *
     * @return The record's text, or "" when nothing was written.
     * @throws IOException When it cannot be read.
     */
    String recorded() throws IOException {
        final Path file = directory.resolve(StubReader.CALLS);
        return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }
}
