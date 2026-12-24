package org.fuin.porelo.agent.api;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.jspecify.annotations.Nullable;

/**
 * The agents installed on this machine, started and handshaken.
 *
 * <p>Replaces the in-binary registry. The difference matters: that one reported what Porelo was
 * compiled with, this one reports what is installed, so an agent added after Porelo shipped is
 * visible without Porelo changing.
 *
 * <p><strong>One agent failing does not hide the others.</strong> A binary that will not start, or
 * speaks a protocol this Porelo does not know, is recorded as a problem against its own name and
 * the rest are still usable - otherwise a single bad package makes the machine look like it has no
 * agents at all.
 */
public class InstalledAgents implements AutoCloseable {

    private final Map<String, InstalledAgent> agents = new LinkedHashMap<>();

    private final Map<String, String> failures = new LinkedHashMap<>();

    private final Map<Path, Path> ignored = new LinkedHashMap<>();

    /**
     * Starts every agent found in a directory, every time limit at its default.
     *
     * @param directory Where to look.
     * @param socketDirectory Where to create sockets.
     */
    public InstalledAgents(AgentDirectory directory, Path socketDirectory) {
        this(directory, socketDirectory, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Starts every agent found in a directory.
     *
     * @param directory Where to look.
     * @param socketDirectory Where to create sockets.
     * @param limits The factors their time limits follow.
     */
    public InstalledAgents(
            AgentDirectory directory,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits) {
        this(directory, socketDirectory, limits, null);
    }

    /**
     * Starts every agent found in a directory, every call to one traced.
     *
     * @param directory Where to look.
     * @param socketDirectory Where to create sockets.
     * @param limits The factors their time limits follow.
     * @param tracers Gives what traces the calls to an agent, by the name it is installed under.
     * @return The agents, to be closed by the caller.
     */
    public static InstalledAgents traced(
            AgentDirectory directory,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits,
            Function<String, ClientTracer> tracers) {
        return new InstalledAgents(
                directory, socketDirectory, limits, java.util.Objects.requireNonNull(tracers));
    }

    private InstalledAgents(
            AgentDirectory directory,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits,
            @Nullable Function<String, ClientTracer> tracers) {
        for (final org.fuin.porelo.wire.adapter.AdapterDirectory.Found found : directory.found()) {
            final Path executable = found.executable();
            if (!found.usable()) {
                failures.put(found.name(), String.valueOf(found.refusal()));
                continue;
            }
            try {
                final InstalledAgent agent =
                        tracers == null
                                ? new InstalledAgent(executable, socketDirectory, limits)
                                : new InstalledAgent(
                                        executable,
                                        socketDirectory,
                                        limits,
                                        tracers.apply(found.name()));
                final InstalledAgent winner = agents.putIfAbsent(agent.name(), agent);
                if (winner != null) {
                    // What a program says in its handshake is its own, whatever its directory is
                    // named: the first to say a name has it, and this one is closed again.
                    agent.close();
                    failures.put(
                            found.name(), nameTaken(executable, agent.name(), winner.executable()));
                }
            } catch (AgentException ex) {
                failures.put(found.name(), ex.getMessage());
            }
        }
        // What the finder hides is not a failure either: the agent runs, and one copy of it only.
        final java.util.Set<Path> running = new java.util.HashSet<>();
        agents.values().forEach(agent -> running.add(agent.executable()));
        directory
                .shadowedBy()
                .forEach(
                        (hidden, winner) -> {
                            if (running.contains(winner)) {
                                ignored.put(hidden, winner);
                            }
                        });
    }

    /**
     * Says why a program is not used for a name another one already has.
     *
     * @param executable The program.
     * @param name The name it says it has.
     * @param winner The program that has it, found first.
     * @return The refusal, as {@link #failures()} holds it.
     */
    public static String nameTaken(final Path executable, final String name, final Path winner) {
        return executable + " is the agent '" + name + "', which " + winner + " is already";
    }

    /**
     * Returns an agent by name.
     *
     * @param name Agent name.
     * @return The agent, or empty if none is installed under that name.
     */
    public Optional<InstalledAgent> find(String name) {
        return Optional.ofNullable(agents.get(name));
    }

    /**
     * Returns an agent by name, or fails saying what is installed.
     *
     * @param name Agent name.
     * @return The agent.
     * @throws AgentException If there is no such agent.
     */
    public InstalledAgent require(String name) {
        return find(name)
                .orElseThrow(
                        () ->
                                new AgentException(
                                        "No agent named '"
                                                + name
                                                + "' is installed. Found: "
                                                + (names().isEmpty()
                                                        ? "none"
                                                        : String.join(", ", names()))));
    }

    /**
     * Returns every agent that started, ordered by name.
     *
     * @return The agents.
     */
    public List<InstalledAgent> all() {
        final List<InstalledAgent> sorted = new ArrayList<>(agents.values());
        sorted.sort(java.util.Comparator.comparing(InstalledAgent::name));
        return List.copyOf(sorted);
    }

    /**
     * Returns the names that started, ordered.
     *
     * @return Agent names.
     */
    public List<String> names() {
        return all().stream().map(InstalledAgent::name).toList();
    }

    /**
     * Returns the binaries that did not start, and why.
     *
     * <p>Reported rather than thrown: an operator needs to be told that the agent they installed is
     * not working, and needs the others to keep working while they fix it.
     *
     * @return File name to reason.
     */
    /**
     * Returns binaries that never run because another one claimed their name first.
     *
     * <p>Distinct from {@link #failures()} on purpose: these are not broken, and the agent they
     * declare is running. What is wrong is only that somebody installed a second copy and cannot
     * see which one they are getting - the failure that is invisible when it happens, because both
     * copies look plausible and the difference shows up as a run behaving unlike the version on
     * screen.
     *
     * <p>The first one found wins, and locations are searched most specific first, so the
     * operator's own copy beats a packaged one. That is a rule rather than scan order, which is why
     * it can be reported at all.
     *
     * @return Binary that is ignored, to the one that runs instead.
     */
    public Map<Path, Path> ignored() {
        return java.util.Collections.unmodifiableMap(ignored);
    }

    public Map<String, String> failures() {
        return Map.copyOf(failures);
    }

    /**
     * Returns how many agents are usable.
     *
     * @return Agent count.
     */
    public int size() {
        return agents.size();
    }

    @Override
    public void close() {
        agents.values().forEach(InstalledAgent::close);
        agents.clear();
    }
}
