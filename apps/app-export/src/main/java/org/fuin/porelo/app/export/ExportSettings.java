package org.fuin.porelo.app.export;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.telemetry.Telemetry;

/** The destinations of this account, in a file the command line alone writes. */
final class ExportSettings {

    private static final String DESTINATIONS = "destinations";

    private final Path file;

    ExportSettings(final Path file) {
        this.file = file;
    }

    static ExportSettings of(final PoreloPaths paths) {
        return new ExportSettings(paths.xdg().config().resolve("telemetry-export.json"));
    }

    /**
     * Returns the destinations, in the order they were added.
     *
     * @return Them; none without a file.
     * @throws IOException The file cannot be read or holds something else.
     */
    List<ExportDestination> destinations() throws IOException {
        return ExportFile.read(
                file,
                List.of(),
                content -> {
                    final List<ExportDestination> found = new ArrayList<>();
                    for (final Object each : (List<?>) member(content, DESTINATIONS)) {
                        found.add(destination((Map<?, ?>) each));
                    }
                    return List.copyOf(found);
                });
    }

    /**
     * Adds a destination.
     *
     * @return Whether it was added; {@code false} when its address is there already.
     */
    boolean add(final ExportDestination added) throws IOException {
        return changed(
                all ->
                        all.stream().noneMatch(each -> each.address().equals(added.address()))
                                && all.add(added));
    }

    /**
     * Removes a destination.
     *
     * @return Whether it was there.
     */
    boolean remove(final URI address) throws IOException {
        return changed(all -> all.removeIf(each -> each.address().equals(address)));
    }

    private boolean changed(final java.util.function.Predicate<List<ExportDestination>> change)
            throws IOException {
        return FileLocks.holding(
                file.resolveSibling(".telemetry-export.lock"),
                () -> {
                    final List<ExportDestination> all = new ArrayList<>(destinations());
                    if (!change.test(all)) {
                        return false;
                    }
                    ExportFile.write(
                            file,
                            Map.of(
                                    DESTINATIONS,
                                    all.stream().map(ExportSettings::written).toList()));
                    return true;
                });
    }

    private static Map<String, Object> written(final ExportDestination destination) {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("id", destination.id());
        written.put("address", destination.address().toString());
        written.put("kinds", destination.kinds().stream().map(ExportKind::word).sorted().toList());
        written.put("projects", destination.projects().stream().sorted().toList());
        written.put(
                "behind",
                Map.of("number", destination.start().number(), "hash", destination.start().hash()));
        written.put("added", destination.added().toString());
        return written;
    }

    private static ExportDestination destination(final Map<?, ?> read) {
        final Set<ExportKind> kinds = new HashSet<>();
        for (final Object word : (List<?>) member(read, "kinds")) {
            kinds.add(Objects.requireNonNull(ExportKind.named((String) word), "a kind it knows"));
        }
        final Set<String> projects = new HashSet<>();
        for (final Object name : (List<?>) member(read, "projects")) {
            projects.add((String) name);
        }
        return new ExportDestination(
                ExportFile.text(read, "id"),
                Objects.requireNonNull(
                        Telemetry.address(ExportFile.text(read, "address")), "a usable address"),
                kinds,
                projects,
                ExportFile.mark((Map<?, ?>) member(read, "behind")),
                Instant.parse(ExportFile.text(read, "added")));
    }

    private static Object member(final Map<?, ?> from, final String name) {
        return Objects.requireNonNull(from.get(name), name);
    }
}
