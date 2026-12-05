package org.fuin.porelo.app.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.app.base.BackupRecords;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.jspecify.annotations.Nullable;

/** Deletes only a recorded backup and forgets it only after file removal succeeds. */
public final class BackupDeleting {
    /** What became of a backup deletion. */
    public enum Outcome {
        NO_SUCH_BACKUP,
        PREVIEWED,
        DELETED,
        FAILED
    }

    /** The project's recorded file and whether to preview it. */
    public record Request(String project, Path bundle, boolean dryRun) {}

    /** The file and reference outcome; a failure is left for the caller to report safely. */
    public record Result(
            Outcome outcome,
            boolean fileRemoved,
            int refs,
            String detail,
            @Nullable Exception failure) {}

    @FunctionalInterface
    interface Delete {
        boolean delete(Path file) throws IOException;
    }

    @FunctionalInterface
    interface Forget {
        void forget(String key, Path file);
    }

    private final Function<String, List<String>> keys;
    private final Function<String, List<BackupRecords.Backup>> records;
    private final Delete delete;
    private final Forget forget;

    /** Uses the project's repository keys and the machine's backup records. */
    public BackupDeleting(PoreloContext context) {
        this(
                project -> keys(context, project),
                new BackupRecords(context.paths().gate().backupRecords()));
    }

    private BackupDeleting(Function<String, List<String>> keys, BackupRecords records) {
        this(keys, records::of, Files::deleteIfExists, records::forget);
    }

    BackupDeleting(
            Function<String, List<String>> keys,
            Function<String, List<BackupRecords.Backup>> records,
            Delete delete,
            Forget forget) {
        this.keys = keys;
        this.records = records;
        this.delete = delete;
        this.forget = forget;
    }

    /** Searches the project's recorded keys before touching a file. */
    public Result delete(Request request) {
        final Path bundle = request.bundle().toAbsolutePath();
        for (final String key : keys.apply(request.project())) {
            final var known =
                    records.apply(key).stream()
                            .filter(backup -> backup.bundle().equals(bundle))
                            .findFirst();
            if (known.isEmpty()) continue;
            final var backup = known.get();
            if (request.dryRun())
                return new Result(Outcome.PREVIEWED, backup.present(), backup.refs(), "", null);
            try {
                final boolean removed = delete.delete(bundle);
                forget.forget(key, bundle);
                return new Result(Outcome.DELETED, removed, backup.refs(), "", null);
            } catch (IOException | RuntimeException ex) {
                return new Result(Outcome.FAILED, false, backup.refs(), "", ex);
            }
        }
        return new Result(
                Outcome.NO_SUCH_BACKUP,
                false,
                0,
                "no backup of '" + request.project() + "' at " + bundle,
                null);
    }

    private static List<String> keys(PoreloContext context, String project) {
        final List<String> keys = new ArrayList<>(List.of(project));
        try {
            for (final var repository : GateSupport.byName(context, project).allRepositories()) {
                final String key = GateSupport.recordKey(project, repository.name());
                if (!keys.contains(key)) keys.add(key);
            }
        } catch (RuntimeException ex) {
            // An unreadable project still has the backups recorded under its own name.
        }
        return keys;
    }
}
