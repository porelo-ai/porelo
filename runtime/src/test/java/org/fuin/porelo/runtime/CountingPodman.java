package org.fuin.porelo.runtime;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Podman that counts what it is asked: for a test outside the runtime of how often a report asks,
 * that then knows none of podman's command lines.
 */
public final class CountingPodman extends FakeCommandRunner {

    private static final String NAMES = "podman ps --all --format {{.Names}}";

    private static final String LISTING = "podman ps --all";

    /** Named by each listing but the first, or {@code null}. */
    private volatile @Nullable String started;

    /** Creates it, with no container and no image. */
    public CountingPodman() {
        answering("podman version", "5.7.0\n");
    }

    /**
     * Has two task images, of the projects {@code uc} and {@code other}.
     *
     * @return This instance.
     */
    public CountingPodman withImages() {
        answering("podman images", "localhost/porelo/uc\nlocalhost/porelo/other\n");
        answering("podman image inspect", "2026-01-01T00:00:00Z\n");
        return this;
    }

    /**
     * Has a running container of Porelo's.
     *
     * @param name Its name.
     * @return This instance.
     */
    public CountingPodman running(final String name) {
        answering(NAMES, name + "\n");
        answering(LISTING, name + "\tUp 1 second\t1\t0\n");
        return this;
    }

    /**
     * Has a container start right after the containers were listed for the first time.
     *
     * @param name Its name.
     * @return This instance.
     */
    public CountingPodman startingAfterAListing(final String name) {
        started = name;
        return this;
    }

    @Override
    public CommandResult run(final Command command) {
        final boolean listedBefore = lines().stream().anyMatch(line -> line.startsWith(LISTING));
        final CommandResult answer = super.run(command);
        final String name = started;
        return name != null && listedBefore && command.describe().equals(NAMES)
                ? new CommandResult(command, 0, name + "\n", "")
                : answer;
    }

    /**
     * Counts how often each question was asked.
     *
     * @return The times by question: {@code containers}, the {@code names} of the containers,
     *     {@code images}, {@code image} for one image's labels, and {@code version}.
     */
    public Map<String, Integer> asked() {
        final Map<String, Integer> times = new TreeMap<>();
        for (final String line : lines()) {
            final String question = question(line);
            if (question != null) {
                times.merge(question, 1, Integer::sum);
            }
        }
        return times;
    }

    /**
     * Counts the listings of containers and images so far.
     *
     * @return How many.
     */
    public int listings() {
        final Map<String, Integer> asked = asked();
        return List.of("containers", "names", "images").stream()
                .mapToInt(question -> asked.getOrDefault(question, 0))
                .sum();
    }

    private static @Nullable String question(final String line) {
        if (line.equals(NAMES)) {
            return "names";
        }
        if (line.startsWith(LISTING)) {
            return "containers";
        }
        if (line.startsWith("podman images")) {
            return "images";
        }
        if (line.startsWith("podman image inspect")) {
            return "image";
        }
        return line.startsWith("podman version") ? "version" : null;
    }
}
