package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.testsupport.NetworkServicesStandIn;
import org.fuin.porelo.core.project.ContainerName;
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
                        "/usr/bin/porelo",
                        runtime.toString())
                .writeTo(durable.resolve("sidecar.json"));
    }

    /** Records the resolver and proxy a start gave the task, before its other helpers. */
    public static void resolverAndProxy(PoreloContext context, String container)
            throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        java.nio.file.Files.createDirectories(state);
        resolverAndProxy(state, state);
    }

    /** As the other, in the directory its record is read from. */
    public static void resolverAndProxy(Path state, Path record) throws IOException {
        final java.util.List<TaskHelpers.Helper> helpers = new java.util.ArrayList<>();
        helpers.add(
                new TaskHelpers.Helper(
                        "egress",
                        NetworkServicesStandIn.recorded(state),
                        java.util.Map.of(),
                        TaskHelpers.BEFORE));
        helpers.addAll(TaskHelpers.readFrom(record).helpers());
        new TaskHelpers(helpers).writeTo(record);
        final Path host = record.resolve("host-address");
        if (!java.nio.file.Files.exists(host)) {
            java.nio.file.Files.writeString(host, "169.254.1.2");
        }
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
