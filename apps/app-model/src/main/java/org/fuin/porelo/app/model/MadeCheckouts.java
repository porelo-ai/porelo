package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectPaths;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * The checkouts Porelo made of several repositories on this machine, and the project each stands
 * in.
 *
 * <p>No project file names one: it is this account's alone. A project read here gets its own added
 * as repositories, and {@code default}'s are marked, so that whoever reads a project finds them
 * without asking this record.
 */
public final class MadeCheckouts {

    /** How long one source may take to arrive, times the services factor. */
    private static final java.time.Duration FETCH = java.time.Duration.ofMinutes(15);

    /** What such a repository says of itself. */
    static final String DESCRIPTION = "A checkout Porelo made on this machine";

    private static final int VERSION = 1;

    private final Supplier<ProjectPaths> paths;

    /**
     * Creates it.
     *
     * @param context This machine.
     */
    public MadeCheckouts(final PoreloContext context) {
        this(() -> context.paths().projects());
    }

    /**
     * Creates it for a program whose context does not stand yet.
     *
     * @param paths Where the account's records lie, asked at each use.
     */
    public MadeCheckouts(final Supplier<ProjectPaths> paths) {
        this.paths = paths;
    }

    /**
     * One made checkout.
     *
     * @param path Where it lies.
     * @param project The project it stands in.
     * @param repository Its repository's name there.
     */
    public record Made(String path, String project, String repository) {

        /**
         * Returns the contract's {@code MadeCheckout}.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("path", path);
            map.put("project", project);
            map.put("repository", repository);
            return map;
        }
    }

    /**
     * Returns the folder a new checkout is made in when its start names none.
     *
     * @param context This machine.
     * @return The account's own choice, else a folder of its own in the home.
     */
    public static Path folder(final PoreloContext context) {
        final Path chosen = context.account().checkouts();
        return chosen != null ? chosen : context.paths().xdg().home().resolve("porelo-checkouts");
    }

    /**
     * Returns every made checkout, a removed one's entry among them.
     *
     * @return Them, in the order they were made.
     * @throws ProjectException When the record does not read.
     */
    public List<Made> all() {
        final String text;
        try {
            text = Files.readString(record(), StandardCharsets.UTF_8);
        } catch (final NoSuchFileException ex) {
            return List.of();
        } catch (final IOException ex) {
            throw unreadable();
        }
        final Object parsed;
        try {
            parsed = Json.parseExact(text);
        } catch (final JsonException ex) {
            throw unreadable();
        }
        if (!(parsed instanceof Map<?, ?> whole)
                || !(whole.get("version") instanceof Number version)
                || version.longValue() != VERSION
                || !(whole.get("checkouts") instanceof List<?> listed)) {
            throw unreadable();
        }
        final List<Made> all = new ArrayList<>();
        for (final Object each : listed) {
            if (!(each instanceof Map<?, ?> row)
                    || !(row.get("path") instanceof String path)
                    || !path.startsWith("/")
                    || !(row.get("project") instanceof String project)
                    || !(row.get("repository") instanceof String repository)
                    || !repository.matches(Repository.NAME_PATTERN)) {
                throw unreadable();
            }
            all.add(new Made(path, project, repository));
        }
        return all;
    }

    /**
     * Returns the made checkout a project's repository is.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @return It, or {@code null} when that repository is none.
     */
    public @Nullable Made of(final String project, final String repository) {
        return all().stream()
                .filter(
                        each ->
                                each.project().equals(project)
                                        && each.repository().equals(repository))
                .findFirst()
                .orElse(null);
    }

    /**
     * Keeps one.
     *
     * @param made It.
     * @throws ProjectException When the project has a made checkout of that name already, or the
     *     record cannot be read or written; it is then as it was.
     */
    public void keep(final Made made) {
        changing(
                all -> {
                    // One whose folder the person removed gives its name back, and its place, where
                    // the new one's folder stands by now.
                    all.removeIf(
                            each ->
                                    each.path().equals(made.path())
                                            || !there(each) && taken(each, made));
                    if (all.stream().anyMatch(each -> taken(each, made))) {
                        throw new ProjectException(
                                "'"
                                        + made.project()
                                        + "' has a checkout called '"
                                        + made.repository()
                                        + "' on this machine already");
                    }
                    all.add(made);
                    return true;
                });
    }

    private static boolean taken(final Made one, final Made other) {
        return one.project().equals(other.project()) && one.repository().equals(other.repository())
                || one.path().equals(other.path());
    }

    /**
     * Forgets one.
     *
     * @param path Where it lies.
     * @return Whether it was kept.
     * @throws ProjectException When the record cannot be read or written; it is then as it was.
     */
    public boolean forget(final String path) {
        if (all().stream().noneMatch(each -> each.path().equals(path))) {
            return false;
        }
        return changing(all -> all.removeIf(each -> each.path().equals(path)));
    }

    /**
     * Returns a project as this machine has it, with the checkouts made here.
     *
     * @param project The project as its file says.
     * @return It, its made checkouts added, {@code default}'s marked.
     * @throws ProjectException When the record does not read, or the project's file names a
     *     repository as a checkout made here is called: both would share one mirror, and one's work
     *     could go where the other's does.
     */
    public Project placed(final Project project) {
        final List<Made> here =
                all().stream()
                        .filter(each -> each.project().equals(project.name()) && there(each))
                        .toList();
        if (here.isEmpty()) {
            return project;
        }
        final List<Repository> rows = new ArrayList<>(project.repositories());
        for (final Made each : here) {
            final int named = named(rows, each.repository());
            if (named >= 0 && each.path().equals(rows.get(named).upstream())) {
                rows.set(named, rows.get(named).madeHere());
            } else if (DefaultProject.is(project.name())) {
                // Taken out of it by the person, and no repository of theirs any more.
                continue;
            } else if (named >= 0 || each.repository().equals(project.ownRepository().name())) {
                throw new ProjectException(
                        "'"
                                + project.name()
                                + "' names a repository '"
                                + each.repository()
                                + "', and so is the checkout called that Porelo made for it at "
                                + each.path()
                                + ". Name the repository differently in the project file, or remove"
                                + " that folder once its work is released");
            } else {
                rows.add(new Repository(each.repository(), each.path(), DESCRIPTION).madeHere());
            }
        }
        return project.withRepositories(rows);
    }

    private static int named(final List<Repository> rows, final String name) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean there(final Made made) {
        return Files.isDirectory(Path.of(made.path()), LinkOption.NOFOLLOW_LINKS);
    }

    private Path record() {
        return paths.get().subtreeSources().resolveSibling("made-checkouts.json");
    }

    private ProjectException unreadable() {
        return new ProjectException(
                "the checkouts Porelo made on this machine cannot be read from "
                        + record()
                        + ". Repair the file, or remove it: the checkouts themselves stay, and no"
                        + " project offers them any more");
    }

    /** A change to the list, which answers whether it changed anything. */
    private interface Change {

        boolean made(List<Made> all);
    }

    private boolean changing(final Change change) {
        final Path file = record();
        try {
            return SubtreeSources.AccountRecord.changing(
                    file,
                    () -> {
                        final List<Made> all = new ArrayList<>(all());
                        final boolean changed = change.made(all);
                        if (changed) {
                            final Map<String, Object> whole = new LinkedHashMap<>();
                            whole.put("version", VERSION);
                            whole.put("checkouts", all.stream().map(Made::asMap).toList());
                            SubtreeSources.AccountRecord.write(file, whole);
                        }
                        return changed;
                    });
        } catch (final IOException ex) {
            throw new ProjectException(
                    "the checkouts Porelo made on this machine cannot be written to " + file, ex);
        }
    }

    /**
     * Returns what makes a checkout, with the credentials of the repository it becomes.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param repository The repository's name.
     * @return It.
     */
    public static org.fuin.porelo.gate.SubtreeCheckout making(
            final PoreloContext context, final String project, final String repository) {
        return new org.fuin.porelo.gate.SubtreeCheckout(
                GateSupport.unattended(context),
                new org.fuin.porelo.gate.SourceRemote(
                        GateSupport.unattended(context),
                        GateSupport.credentials(context, project, repository),
                        lent -> UpstreamProbe.bounded(lent, context.limits()),
                        context.limits().services(FETCH)));
    }
}
