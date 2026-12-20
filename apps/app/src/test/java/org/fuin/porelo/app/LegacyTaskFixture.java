package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.Sidecar;

/** The id and sidecar a legacy start writes, independent of a task's spelling. */
public final class LegacyTaskFixture {
    private LegacyTaskFixture() {}

    /** Public for the tests that use it, which live in another package. */
    public static void record(PoreloContext context, String container, String project, String id)
            throws IOException {
        final Path runtime = context.paths().tasks().containerState(container);
        final Path durable = context.paths().tasks().taskRecord(container);
        Sidecar.recordId(durable, id);
        // TaskState.save copies the sidecar unchanged: its paths still name the runtime directory.
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        runtime.resolve("ruleset.nft").toString(),
                        runtime.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        runtime.toString())
                .writeTo(durable.resolve("sidecar.json"));
    }

    /** Records that a task's start named a conversation, as a start keeps it. */
    public static void inConversation(PoreloContext context, String container, String conversation)
            throws IOException {
        final Path durable = context.paths().tasks().taskRecord(container);
        java.nio.file.Files.createDirectories(durable);
        new org.fuin.porelo.wire.TaskProfile(
                        1,
                        null,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        null,
                        null,
                        "2026-01-01T00:00:00Z",
                        null,
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        conversation)
                .writeTo(durable);
    }

    /** Public for the tests that use it, which live in another package. */
    public static String listed(String rows, String id) {
        return rows.lines()
                .map(
                        row -> {
                            final String[] fields = row.split("\t", -1);
                            if (!ContainerName.isTask(fields[0]) || fields.length > 8) {
                                return row;
                            }
                            final String[] complete = Arrays.copyOf(fields, 9);
                            Arrays.fill(complete, fields.length, 9, "");
                            complete[8] = id;
                            return String.join("\t", complete);
                        })
                .collect(Collectors.joining("\n"));
    }
}
