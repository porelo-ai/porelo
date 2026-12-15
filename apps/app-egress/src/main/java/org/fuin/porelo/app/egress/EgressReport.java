package org.fuin.porelo.app.egress;

import java.io.PrintWriter;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.ForgeFactsView;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * What a task may reach, and where each destination came from.
 *
 * <p>Split out of {@code TaskRunCommand}, which had grown to hold six unrelated concerns. This one
 * answers a single question - which hosts are open to this task and who decided so - and it is what
 * an operator reads at the top of every run, so it is worth being able to find.
 *
 * <p>Every destination carries its origin because "what is open" and "who decided this" are
 * different questions, and only the second tells an operator what to change.
 */
public final class EgressReport {

    private EgressReport() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the hosts the project declared, each mapped to where it came from. What a task may
     * reach is the project's alone, whichever of its repositories it works on.
     *
     * @param project The project.
     * @param sets Where the installed sets are found.
     * @return Host to origin, empty when the project declared nothing.
     */
    public static java.util.Map<String, String> projectEgress(
            Project project, org.fuin.porelo.shield.EgressSetDirectory sets) {
        final org.fuin.porelo.core.project.Egress egress = project.egress();
        if (egress.isEmpty()) {
            return java.util.Map.of();
        }
        final java.util.Map<String, String> origins = new java.util.LinkedHashMap<>();
        sets.origins(egress.sets()).forEach((host, set) -> origins.put(host, "set " + set));
        // A directly named host wins the label: an operator who wrote it down should see it
        // reported as their own decision, not as whichever set happens to contain it too.
        egress.domains().forEach(domain -> origins.put(domain, "project"));
        return origins;
    }

    /**
     * Returns every name a task refuses whatever allows it, each with who refused it.
     *
     * <p>One declaration read once, for the report and for the resolver alike, so the two cannot
     * drift: what an operator is told is refused is what the task's resolver answers NXDOMAIN for.
     *
     * @param selected The chosen agent, or {@code null}.
     * @param project The project.
     * @return Host to who refused it - the agent or the project - first one wins.
     */
    public static java.util.Map<String, String> refusals(
            @Nullable InstalledAgent selected, Project project) {
        final java.util.Map<String, String> refused = new java.util.LinkedHashMap<>();
        if (selected != null) {
            selected.definition()
                    .refusedDomains()
                    .forEach(
                            domain ->
                                    refused.putIfAbsent(
                                            domain, "agent " + selected.definition().name()));
        }
        project.egress().refused().forEach(domain -> refused.putIfAbsent(domain, "project"));
        return refused;
    }

    /**
     * What may be reached, and who granted each host.
     *
     * @param domains Hosts the resolver will answer for, in the order the sources were consulted.
     * @param origins The same hosts, each mapped to the source that granted it.
     */
    public record Reachable(
            java.util.List<String> domains, java.util.Map<String, String> origins) {}

    /**
     * Puts the three sources together, first grant wins.
     *
     * <p>One implementation because two callers need the same answer: the run that builds the
     * resolver configuration from it, and the editor that shows what a project may reach without
     * starting anything. Two would drift, and the one that drifted would be the one nobody was
     * watching.
     *
     * @param selected The chosen agent, or {@code null} when the task has none.
     * @param serving The provider serving it, or {@code null}.
     * @param projectOrigins What the project itself declared, from {@link #projectEgress}.
     * @return The hosts and their origins.
     */
    public static Reachable compose(
            @Nullable InstalledAgent selected,
            @Nullable SelectedProvider serving,
            java.util.Map<String, String> projectOrigins) {

        final java.util.List<String> domains =
                new java.util.ArrayList<>(
                        selected == null
                                ? java.util.List.of()
                                : selected.definition().allowedDomains());
        final java.util.Map<String, String> origins = new java.util.LinkedHashMap<>();
        if (selected != null) {
            selected.definition()
                    .allowedDomains()
                    .forEach(
                            host ->
                                    origins.putIfAbsent(
                                            host, "agent " + selected.definition().name()));
        }
        // The provider's own host, which the agent no longer restates. It has to be here or the
        // firewall denies it: measured, one agent contacts the provider before it starts and quits
        // when it cannot, whatever the credential is.
        if (serving != null) {
            for (final String host : serving.definition().domains()) {
                if (!domains.contains(host)) {
                    domains.add(host);
                }
                origins.putIfAbsent(host, "provider " + serving.definition().name());
            }
        }
        projectOrigins.forEach(
                (host, origin) -> {
                    if (!domains.contains(host)) {
                        domains.add(host);
                    }
                    origins.putIfAbsent(host, origin);
                });
        // Unmodifiable, not copied into a hash map: this is read in the order the sources were
        // consulted - the agent's own hosts, then its provider's, then the project's - and a report
        // whose order changes between runs is one nobody can diff against yesterday's.
        return new Reachable(
                java.util.List.copyOf(domains), java.util.Collections.unmodifiableMap(origins));
    }

    /**
     * Returns the sentence that says what reaching a forge costs, or {@code null}.
     *
     * <p>Said wherever a forge becomes reachable - at the top of a run, and when an edit opens one
     * - because that is the moment the gate stops being a wall and becomes a convention.
     *
     * @param project The project.
     * @param origins Hosts and their origins.
     * @param facts What the installed adapters declare: a host is a forge's when an adapter's git
     *     addresses or known hosts name it or a host above it.
     * @return The sentence, or {@code null} when no forge is open or the class does not care.
     */
    @Nullable
    static String forgeNote(
            Project project, java.util.Map<String, String> origins, ForgeFactsView facts) {
        final java.util.List<String> forges =
                origins.keySet().stream().filter(facts::isForgeHost).toList();
        if (forges.isEmpty()
                || project.securityClass() != org.fuin.porelo.core.project.SecurityClass.GUARDED) {
            return null;
        }
        // Named, not listed: a whole set is eight hosts, and eight names in one sentence is a line
        // nobody reads - which would defeat the point of warning at all.
        final String first = named(forges.get(0), facts);
        final String what =
                forges.size() == 1
                        ? first + " is"
                        : first
                                + " and "
                                + (forges.size() - 1)
                                + " more forge host"
                                + (forges.size() == 2 ? "" : "s")
                                + " are";
        return what
                + " reachable, so the gate now rests on this container holding no credential"
                + " for them";
    }

    /** A host as the adapter labels it, else bare. */
    private static String named(String host, ForgeFactsView facts) {
        return facts.label(host).map(label -> label + " (" + host + ")").orElse(host);
    }

    /**
     * Returns the origins a task can reach: those not refused by their own name.
     *
     * <p>Not those under a refused name too: the resolver takes the longest match, so a refused
     * name loses to a host under it that is allowed by its own, longer name, and that host is
     * reached.
     *
     * <p>One place, so the report, the dry run and the daemon's answer say the same.
     *
     * @param origins Host to who opened it.
     * @param refused Host to who refused it.
     * @return The origins left, in their order.
     */
    static java.util.Map<String, String> reachable(
            java.util.Map<String, String> origins, java.util.Map<String, String> refused) {
        final java.util.Map<String, String> reachable = new java.util.LinkedHashMap<>();
        origins.forEach(
                (host, origin) -> {
                    if (!refused.containsKey(host)) {
                        reachable.put(host, origin);
                    }
                });
        return reachable;
    }

    /**
     * Prints every destination a task may reach, with who decided it.
     *
     * <p>One list rather than a line per source, because the question an operator has is "what can
     * this reach, and who said so" - and four differently shaped lines do not answer it. A
     * destination that was deliberately refused is listed too, and marked: "we said no" and "nobody
     * mentioned it" are different states, and only one of them is a thing to go and fix.
     *
     * <p>The project's own host services are listed with it; a task's start passes its
     * repository's.
     *
     * @param project The project.
     * @param origins Host to the origin that granted it, in the order the sources were consulted.
     * @param refused Hosts refused whatever allows them, each with who refused it.
     * @param out Where to report.
     */
    static void reportReachable(
            Project project,
            java.util.Map<String, String> origins,
            java.util.Map<String, String> refused,
            PrintWriter out) {
        reportReachable(project, origins, refused, project.egress().hostServices(), out);
    }

    /**
     * Prints what a task may reach as {@link #reportReachable(Project, java.util.Map,
     * java.util.Map, PrintWriter)} does, naming a forge's hosts as the installed adapters declare
     * them.
     *
     * @param project The project.
     * @param origins Host to the origin that granted it.
     * @param refused Hosts refused whatever allows them, each with who refused it.
     * @param facts What the installed adapters declare.
     * @param out Where to report.
     */
    static void reportReachable(
            Project project,
            java.util.Map<String, String> origins,
            java.util.Map<String, String> refused,
            ForgeFactsView facts,
            PrintWriter out) {
        reportReachable(project, origins, refused, project.egress().hostServices(), facts, out);
    }

    /**
     * Prints every destination a task may reach, with who decided it, and the services it reaches
     * on this host.
     *
     * <p>A host service is not in the allow set: the task's resolver answers it with the gate's
     * address and the firewall opens TCP 443 there. Listed apart, so nobody reads it as a grant.
     *
     * @param project The project.
     * @param origins Host to the origin that granted it, in the order the sources were consulted.
     * @param refused Hosts refused whatever allows them, each with who refused it.
     * @param hostServices Names the task reaches on this host.
     * @param out Where to report.
     */
    public static void reportReachable(
            Project project,
            java.util.Map<String, String> origins,
            java.util.Map<String, String> refused,
            java.util.List<String> hostServices,
            PrintWriter out) {
        reportReachable(project, origins, refused, hostServices, ForgeFactsView.NONE, out);
    }

    /**
     * Prints every destination a task may reach, with who decided it, and the services it reaches
     * on this host, a forge's hosts named as the installed adapters declare them.
     *
     * @param project The project.
     * @param origins Host to the origin that granted it, in the order the sources were consulted.
     * @param refused Hosts refused whatever allows them, each with who refused it.
     * @param hostServices Names the task reaches on this host.
     * @param facts What the installed adapters declare; with none, no host is called a forge's.
     * @param out Where to report.
     */
    public static void reportReachable(
            Project project,
            java.util.Map<String, String> origins,
            java.util.Map<String, String> refused,
            java.util.List<String> hostServices,
            ForgeFactsView facts,
            PrintWriter out) {
        reportHosts(project, origins, refused, hostServices.isEmpty(), facts, out);
        final int width = hostServices.stream().mapToInt(String::length).max().orElse(0);
        String label = "host service";
        for (final String name : hostServices) {
            out.printf("%-14s %-" + width + "s  port 443 on this host%n", label, name);
            label = "";
        }
        out.flush();
    }

    private static void reportHosts(
            Project project,
            java.util.Map<String, String> origins,
            java.util.Map<String, String> refused,
            boolean saysNothing,
            ForgeFactsView facts,
            PrintWriter out) {

        final java.util.Map<String, String> reachable = reachable(origins, refused);

        if (origins.isEmpty() && refused.isEmpty()) {
            if (saysNothing) {
                out.println(
                        "reachable      nothing - no agent, provider or project declared a host");
            }
            out.flush();
            return;
        }

        final int width =
                java.util.stream.Stream.concat(
                                reachable.keySet().stream(), refused.keySet().stream())
                        .mapToInt(String::length)
                        .max()
                        .orElse(0);

        String label = "reachable";
        for (final java.util.Map.Entry<String, String> entry : reachable.entrySet()) {
            out.printf("%-14s %-" + width + "s  %s%n", label, entry.getKey(), entry.getValue());
            label = "";
        }
        for (final java.util.Map.Entry<String, String> entry : refused.entrySet()) {
            out.printf(
                    "%-14s %-" + width + "s  %s%n",
                    label,
                    entry.getKey(),
                    "refused on purpose by " + entry.getValue());
            label = "";
        }
        out.println("               ports 80 and 443; everything else is NXDOMAIN");
        if (!refused.isEmpty()) {
            // What a refusal is worth, said where it is made: nothing here pretends it is more.
            out.println(
                    "               a refusal is of a name: an address a refused host shares with an"
                            + " allowed one stays reachable");
        }

        // Said once, here, where the grants are. Not refused: an agent legitimately clones
        // dependencies from a forge.
        final String forges = forgeNote(project, reachable, facts);
        if (forges != null) {
            out.println("               " + forges);
        }
        out.flush();
    }
}
