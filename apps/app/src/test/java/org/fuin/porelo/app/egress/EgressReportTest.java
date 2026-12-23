package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.Egress;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.shield.EgressSetDirectory;
import org.fuin.porelo.shield.EgressSetException;
import org.junit.jupiter.api.Test;

/**
 * Tests for what a task reports it may reach, and where each destination came from.
 *
 * <p>Against the sets this repository actually ships, not a fixture copy of them: the report is
 * only worth anything if the names in a project file resolve to the hosts an operator was shown.
 */
class EgressReportTest {

    private static final EgressSetDirectory SETS =
            new EgressSetDirectory(List.of(Path.of("..", "..", "egress")));

    private static Project project(SecurityClass securityClass, Egress egress) {
        return Project.builder()
                .name("demo")
                .description("")
                .securityClass(securityClass)
                .baseImage("ubuntu:24.04")
                .imageSnippet(null)
                .upstream(
                        securityClass == SecurityClass.ONLINE
                                ? "git@git.example:you/demo.git"
                                : null)
                .limits(org.fuin.porelo.core.project.Limits.defaults())
                .egress(egress)
                .build();
    }

    private static String report(
            Project project, Map<String, String> origins, Map<String, String> refused) {
        final StringWriter written = new StringWriter();
        final PrintWriter out = new PrintWriter(written);
        EgressReport.reportReachable(project, origins, refused, FACTS, out);
        out.flush();
        return written.toString();
    }

    /** One adapter declaring a forge, its raw-content host labeled. */
    private static final org.fuin.porelo.app.base.ForgeFactsView FACTS =
            org.fuin.porelo.app.base.ForgeFactsView.of(
                    List.of(
                            new org.fuin.porelo.wire.adapter.AdapterDescription(
                                            "acme", List.of(), List.of("https://forge.example/"))
                                    .withFacts(
                                            new org.fuin.porelo.wire.adapter.ForgeFacts(
                                                    List.of(),
                                                    List.of(),
                                                    null,
                                                    null,
                                                    List.of(
                                                            new org.fuin.porelo.wire.adapter
                                                                    .ForgeFacts.KnownHost(
                                                                    "content.example",
                                                                    "Forge content")),
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null))));

    @Test
    void namesEachHostServiceAndItsPort() {

        // Reached on the host, not through the allow set: without its own line a task's start
        // said nothing of the one thing it could reach on this machine.
        final StringWriter written = new StringWriter();
        final PrintWriter out = new PrintWriter(written);
        EgressReport.reportReachable(
                project(SecurityClass.GUARDED, new Egress(List.of(), List.of())),
                Map.of(),
                Map.of(),
                List.of("forge.example", "registry.example"),
                out);
        out.flush();

        assertThat(written.toString())
                .as("each host service on a line of its own, with its port")
                .contains("host service   forge.example     port 443 on this host")
                .contains("               registry.example  port 443 on this host")
                .doesNotContain("reachable      nothing");
    }

    @Test
    void namesTheSetThatGrantedEachHost() {

        final Map<String, String> origins =
                EgressReport.projectEgress(
                        project(SecurityClass.GUARDED, new Egress(List.of("maven"), List.of())),
                        SETS);

        assertThat(origins)
                .containsEntry("repo.maven.apache.org", "set maven")
                .containsEntry("central.sonatype.com", "set maven");
    }

    @Test
    void aDirectlyNamedHostIsReportedAsTheOperatorsOwnDecision() {

        // It may also appear in a set. Whoever wrote it down by hand should see it back as their
        // own decision rather than as whichever set happens to contain it too.
        final Map<String, String> origins =
                EgressReport.projectEgress(
                        project(
                                SecurityClass.GUARDED,
                                new Egress(List.of("maven"), List.of("repo.maven.apache.org"))),
                        SETS);

        assertThat(origins).containsEntry("repo.maven.apache.org", "project");
    }

    @Test
    void aProjectThatDeclaresNothingGrantsNothing() {

        assertThat(EgressReport.projectEgress(project(SecurityClass.GUARDED, Egress.none()), SETS))
                .isEmpty();
    }

    @Test
    void anUnknownSetStopsTheTask() {

        assertThatThrownBy(
                        () ->
                                EgressReport.projectEgress(
                                        project(
                                                SecurityClass.GUARDED,
                                                new Egress(List.of("mvn"), List.of())),
                                        SETS))
                .isInstanceOf(EgressSetException.class)
                .hasMessageContaining("Unknown egress set 'mvn'");
    }

    @Test
    void reportsEveryDestinationWithWhoDecidedIt() {

        final String report =
                report(
                        project(SecurityClass.GUARDED, Egress.none()),
                        new java.util.LinkedHashMap<>(Map.of()) {
                            {
                                put("platform.agent-a.example", "agent agent-a");
                                put("api.provider-a.example", "provider provider-a");
                                put("repo.maven.apache.org", "set maven");
                                put("nexus.corp.example", "project");
                            }
                        },
                        Map.of());

        // Padded to the longest host, so the pairing is asserted rather than the spacing.
        assertThat(report.lines().map(line -> line.replaceAll("\\s+", " ").strip()))
                .contains(
                        "reachable platform.agent-a.example agent agent-a",
                        "api.provider-a.example provider provider-a",
                        "repo.maven.apache.org set maven",
                        "nexus.corp.example project");
        assertThat(report).contains("ports 80 and 443");
    }

    @Test
    void keepsARefusedDestinationDistinctFromOneNobodyAdded() {

        // Two different states. Only one of them is something to go and fix, and a report that
        // showed neither would leave an operator guessing which they were looking at.
        final String report =
                report(
                        project(SecurityClass.GUARDED, Egress.none()),
                        Map.of("example.com", "agent stub"),
                        Map.of("example.net", "agent stub"));

        assertThat(report.lines().map(line -> line.replaceAll("\\s+", " ").strip()))
                .contains(
                        "reachable example.com agent stub",
                        "example.net refused on purpose by agent stub")
                .contains(
                        "a refusal is of a name: an address a refused host shares with an allowed one stays reachable");
    }

    @Test
    void aRefusedHostIsNotAlsoListedAsReachable() {
        // A preview must not invite a build to depend on a host its resolver refuses, nor hide one
        // it reaches: the longest match decides, so a host allowed by its own name under a refused
        // one is reached.
        final String report =
                report(
                        project(SecurityClass.GUARDED, Egress.none()),
                        Map.of(
                                "git.example", "project",
                                "raw.git.example", "project",
                                "notgit.example", "project"),
                        Map.of("git.example", "agent stub"));

        assertThat(
                        report.lines()
                                .map(line -> line.replaceAll("\\s+", " ").strip())
                                .filter(line -> line.endsWith(" project"))
                                .map(line -> line.replaceFirst("^reachable ", ""))
                                .toList())
                .as("refused by its own name only; the one under it is reached")
                .containsExactlyInAnyOrder("raw.git.example project", "notgit.example project");
        assertThat(report).contains("refused on purpose by agent stub");
    }

    @Test
    void saysSoWhenThereIsNothingToReach() {

        assertThat(report(project(SecurityClass.GUARDED, Egress.none()), Map.of(), Map.of()))
                .contains("nothing - no agent, provider or project declared a host");
    }

    @Test
    void warnsWhenAGuardedProjectCanReachAForge() {

        final String report =
                report(
                        project(SecurityClass.GUARDED, Egress.none()),
                        Map.of("forge.example", "set git-hosting"),
                        Map.of());

        assertThat(report)
                .contains("forge.example is reachable")
                .contains("no credential for them");
    }

    @Test
    void doesNotWarnWhenThereIsNoGateToUndermine() {

        // An online project's agent already pushes to the upstream itself, so there is no review
        // step for a reachable forge to weaken. Warning there would be noise.
        assertThat(
                        report(
                                project(SecurityClass.ONLINE, Egress.none()),
                                Map.of("forge.example", "set git-hosting"),
                                Map.of()))
                .doesNotContain("no credential for them");
    }

    @Test
    void warnsAboutASubdomainOfAForgeToo() {

        assertThat(
                        report(
                                project(SecurityClass.GUARDED, Egress.none()),
                                Map.of("raw.forge.example", "set git-hosting"),
                                Map.of()))
                .contains("raw.forge.example is reachable");
    }

    @Test
    void namesAKnownHostByTheLabelTheAdapterGivesIt() {

        assertThat(
                        report(
                                project(SecurityClass.GUARDED, Egress.none()),
                                Map.of("content.example", "set git-hosting"),
                                Map.of()))
                .contains("Forge content (content.example) is reachable");
    }

    @Test
    void callsNoHostAForgeWhenNoAdapterDeclaresOne() {
        final StringWriter written = new StringWriter();
        final PrintWriter out = new PrintWriter(written);
        EgressReport.reportReachable(
                project(SecurityClass.GUARDED, Egress.none()),
                Map.of("hosting.example", "set git-hosting", "forge.example", "project"),
                Map.of(),
                out);
        out.flush();

        assertThat(written.toString())
                .contains("hosting.example")
                .contains("forge.example")
                .doesNotContain("no credential for them");
    }

    @Test
    void namesOneForgeAndCountsTheRest() {

        // A whole set is eight hosts, and eight names in one sentence is a line nobody reads.
        final String report =
                report(
                        project(SecurityClass.GUARDED, Egress.none()),
                        new java.util.LinkedHashMap<>() {
                            {
                                put("forge.example", "set git-hosting");
                                put("a.forge.example", "set git-hosting");
                                put("b.forge.example", "set git-hosting");
                            }
                        },
                        Map.of());

        assertThat(report)
                .contains("forge.example and 2 more forge hosts are reachable")
                .doesNotContain("a.forge.example,");
    }

    @Test
    void aRefusalSaysWhoMadeItTheAgentFirst() {
        // One declaration read once, for the report and the resolver alike.
        final Project project =
                project(
                        SecurityClass.GUARDED,
                        new Egress(
                                List.of(),
                                List.of("iana.org"),
                                List.of("www.iana.org", "example.net")));

        assertThat(EgressReport.refusals(null, project))
                .containsExactly(
                        Map.entry("www.iana.org", "project"), Map.entry("example.net", "project"));
    }
}
