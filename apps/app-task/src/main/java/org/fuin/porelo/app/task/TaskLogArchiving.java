package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskLogArchive;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Archives task logs and reports at an explicit target or in the machine's private archive
 * directory.
 */
public final class TaskLogArchiving {
    /** A null target asks for a private machine archive. Agent output remains opt-in. */
    public record Request(String task, @Nullable Path target, boolean withAgentOutput) {}

    /** The archive and its entry names. */
    public record Result(Path path, List<String> files) {
        /** Keeps entry names immutable. */
        public Result {
            files = List.copyOf(files);
        }
    }

    private final Path archives;
    private final Clock clock;
    private final Function<String, List<Path>> logs;
    private final Function<String, Map<String, String>> reports;

    /** Uses the machine's task inventory and the existing command report renderer. */
    public TaskLogArchiving(PoreloContext context) {
        this(
                context.paths().xdg().state().resolve("archives"),
                Clock.systemUTC(),
                task ->
                        new TaskInventory(context)
                                .logs(task).stream()
                                        .map(
                                                log ->
                                                        context.paths()
                                                                .tasks()
                                                                .containerState(task)
                                                                .resolve(log.name()))
                                        .toList(),
                task -> TaskArchiveReports.said(context, task));
    }

    TaskLogArchiving(
            Path archives,
            Clock clock,
            Function<String, List<Path>> logs,
            Function<String, Map<String, String>> reports) {
        this.archives = archives;
        this.clock = clock;
        this.logs = logs;
        this.reports = reports;
    }

    /** Creates the archive without replacing an existing file. */
    public Result archive(Request request) throws IOException {
        final Path target;
        if (request.target() == null) {
            target =
                    archives.resolve(
                            TaskLogArchive.defaultName(
                                    ContainerName.unprefixed(request.task()), clock.instant()));
            Directories.create(
                    archives,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        } else target = request.target();
        return new Result(
                target,
                TaskLogArchive.write(
                        target,
                        ContainerName.unprefixed(request.task()),
                        logs.apply(request.task()),
                        reports.apply(request.task()),
                        request.withAgentOutput()));
    }
}
