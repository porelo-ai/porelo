package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.EcosystemFixture;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Resolution;
import org.fuin.porelo.ecosystem.api.Tool;
import org.fuin.porelo.ecosystem.api.ToolAsk;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asking the plugins at a first start: one lookup per question, kept for the yes that one {@link
 * FirstStart} is given.
 */
class FirstStartDetectionTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    private static final String PROXY = "http://proxy.example:3128";

    @TempDir Path root;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    private Path checkout;

    /** How often a plugin was asked to look something up. */
    private final AtomicInteger lookups = new AtomicInteger();

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(XdgPaths.of(key -> null, root), root.resolve("bin")),
                        args -> 0,
                        key -> null);
        checkout = Files.createDirectories(root.resolve("work/shop")).toRealPath();
        runner.answering("--show-toplevel", checkout.toString());
        runner.answering("get-url origin", ORIGIN);
    }

    private void plugin() throws Exception {
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.writeString(
                plugin, "#!/bin/sh\nprintf '" + EcosystemFixture.describe("maven") + "'\n");
        Files.setPosixFilePermissions(plugin, PosixFilePermissions.fromString("rwx------"));
    }

    /** Recognizes one tool, and counts each lookup in {@code counted}, which finds nothing new. */
    private static EcosystemDetector counting(final AtomicInteger counted) {
        return finding(
                counted,
                List.of(
                        new Finding(
                                Finding.Part.TOOLS,
                                "package.maven",
                                "",
                                "pom.xml",
                                1,
                                Finding.Origin.CHECKOUT,
                                false,
                                "")));
    }

    private static EcosystemDetector finding(
            final AtomicInteger counted, final List<Finding> findings) {
        return new EcosystemDetector() {
            @Override
            public Detection detect(
                    final InstalledEcosystems.Description plugin,
                    final Path directory,
                    final Path home) {
                return new Detection(
                        new ProjectKind("test", "Test"), findings, List.of(), List.of());
            }

            @Override
            public Optional<Resolution> resolve(
                    final InstalledEcosystems.Description plugin,
                    final Path directory,
                    final Path home,
                    final List<Finding> findings,
                    final List<Tool> tools,
                    final Map<String, String> proxies) {
                counted.incrementAndGet();
                return Optional.empty();
            }
        };
    }

    private FirstStartDetection detection() {
        return new FirstStartDetection(context, counting(lookups), new FirstStartDraft(context));
    }

    private static Tool javaTool(final String version, final String failure, final String file) {
        return new Tool(
                "java",
                "Java",
                version,
                failure,
                List.of(new ToolAsk("25", file, 1, Finding.Origin.CHECKOUT)),
                List.of("env.JAVA_HOME"));
    }

    private static Finding javaHome(final String value) {
        return new Finding(
                Finding.Part.TOOLS,
                "env.JAVA_HOME",
                value,
                "build.xml",
                1,
                Finding.Origin.CHECKOUT,
                false,
                "");
    }

    private FirstStart.Answer answered(final EcosystemDetector detector) {
        return new FirstStartDetection(context, detector, new FirstStartDraft(context))
                .detected(checkout, checkout, ORIGIN, null);
    }

    @Test
    void everyDroppedFindingStopsItsToolFromReadingAsSetUp() throws Exception {
        // Harm: a tool claims a version even though its unsupported or invalid setup was dropped.
        plugin();
        for (final String key :
                List.of("unsupported.setting", "repository.bad name", "extension.a.b")) {
            final List<Finding> findings = new java.util.ArrayList<>();
            if (key.startsWith("extension.")) {
                findings.add(
                        new Finding(
                                Finding.Part.RULES,
                                "extension.a",
                                "scalar",
                                "build.xml",
                                1,
                                Finding.Origin.CHECKOUT,
                                false,
                                ""));
            }
            findings.add(
                    new Finding(
                            key.startsWith("unsupported") ? Finding.Part.TOOLS : Finding.Part.RULES,
                            key,
                            "value",
                            "build.xml",
                            2,
                            Finding.Origin.CHECKOUT,
                            false,
                            ""));
            final FirstStart.Answer answer =
                    answered(
                            (plugin, directory, home) ->
                                    new Detection(
                                            new ProjectKind("java", "Java"),
                                            findings,
                                            List.of(
                                                    new Tool(
                                                            "java",
                                                            "Java",
                                                            "25",
                                                            "",
                                                            List.of(),
                                                            List.of(key))),
                                            List.of()));
            assertThat(answer.tools())
                    .singleElement()
                    .satisfies(
                            tool -> {
                                assertThat(tool.version()).isEmpty();
                                assertThat(tool.failure()).isNotEmpty();
                            });
            assertThat(answer.failures()).isEmpty();
            final FirstStart.Answer unassociated =
                    answered(
                            (plugin, directory, home) ->
                                    new Detection(
                                            new ProjectKind("java", "Java"),
                                            findings,
                                            List.of(),
                                            List.of()));
            if (key.startsWith("unsupported")) {
                assertThat(unassociated.failures()).isEmpty();
                assertThat(unassociated.found()).extracting(FirstStart.Found::what).contains(key);
            } else {
                assertThat(unassociated.failures()).hasSize(1);
                assertThat(unassociated.notes()).noneMatch(text -> text.contains(key));
            }
        }
    }

    @Test
    void aPrivateExtensionLostByOneAdapterDoesNotFailAnothersTool() throws Exception {
        // Harm: one adapter's rejected private extension clears another adapter's valid setup.
        twoPlugins();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) -> {
                            final List<Finding> findings = new java.util.ArrayList<>();
                            if (plugin.name().equals("maven")) {
                                findings.add(
                                        new Finding(
                                                Finding.Part.RULES,
                                                "extension.a",
                                                "scalar",
                                                "build.xml",
                                                1,
                                                Finding.Origin.CHECKOUT,
                                                false,
                                                ""));
                            }
                            findings.add(
                                    new Finding(
                                            Finding.Part.RULES,
                                            "extension.a.b",
                                            "value",
                                            "build.xml",
                                            2,
                                            Finding.Origin.CHECKOUT,
                                            false,
                                            ""));
                            return new Detection(
                                    new ProjectKind("java", "Java"),
                                    findings,
                                    List.of(
                                            new Tool(
                                                    plugin.name(),
                                                    plugin.name(),
                                                    "25",
                                                    "",
                                                    List.of(),
                                                    List.of("extension.a.b"))),
                                    List.of());
                        });
        assertThat(answer.tools()).hasSize(2);
        assertThat(answer.tools().getFirst().version()).isEmpty();
        assertThat(answer.tools().getFirst().failure()).isNotEmpty();
        assertThat(answer.tools().getLast().version()).isEqualTo("25");
        assertThat(answer.tools().getLast().failure()).isEmpty();
    }

    @Test
    void noToolReadsAsSetUpWhenTheDraftOrOwnFileCannotBeRead() throws Exception {
        // Harm: a tool claims setup when the complete answer cannot propose a repository file.
        plugin();
        for (final boolean ownFile : List.of(false, true)) {
            if (ownFile) Files.createDirectory(checkout.resolve(".porelo.yml"));
            final FirstStart.Answer answer =
                    answered(
                            (plugin, directory, home) ->
                                    new Detection(
                                            new ProjectKind("java", "Java"),
                                            List.of(
                                                    new Finding(
                                                            Finding.Part.RULES,
                                                            ownFile
                                                                    ? "host.repo.example"
                                                                    : "host.bad host",
                                                            "yes",
                                                            "build.xml",
                                                            1,
                                                            Finding.Origin.CHECKOUT,
                                                            false,
                                                            "")),
                                            List.of(
                                                    new Tool(
                                                            "java", "Java", "25", "", List.of(),
                                                            List.of()),
                                                    new Tool(
                                                            "other",
                                                            "Other",
                                                            "1",
                                                            "already failed",
                                                            List.of(),
                                                            List.of())),
                                            List.of()));
            assertThat(answer.tools()).allSatisfy(tool -> assertThat(tool.version()).isEmpty());
            assertThat(answer.tools().getFirst().failure())
                    .isEqualTo("no repository file was proposed");
            assertThat(answer.tools().getLast().failure()).isEqualTo("already failed");
            assertThat(answer.failures()).hasSize(1);
            assertThat(answer.notes())
                    .noneMatch(
                            text ->
                                    text.contains("does not read")
                                            || text.contains("makes no repository file"));
        }
    }

    private void twoPlugins() throws Exception {
        plugin();
        org.fuin.porelo.testing.Adapters.install(
                context.paths().adapterRoots().getFirst(),
                "other",
                "#!/bin/sh\nprintf '" + EcosystemFixture.describe("other") + "'\n");
    }

    @Test
    void aDisagreementFailsEveryToolThatNamesItsKeyAlone() throws Exception {
        // Harm: a discarded setup reads as usable, or its failure is repeated as a remark.
        twoPlugins();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        List.of(javaHome("/opt/" + plugin.name())),
                                        List.of(
                                                new Tool(
                                                        plugin.name(),
                                                        plugin.name(),
                                                        "25",
                                                        "already unavailable",
                                                        List.of(),
                                                        List.of("env.JAVA_HOME"))),
                                        List.of()));

        assertThat(answer.tools())
                .hasSize(2)
                .allSatisfy(
                        tool -> {
                            assertThat(tool.version()).isEmpty();
                            assertThat(tool.failure())
                                    .startsWith("already unavailable; ")
                                    .containsOnlyOnce("neither was taken");
                        });
        assertThat(answer.failures()).isEmpty();
        assertThat(answer.notes()).noneMatch(text -> text.contains("neither was taken"));
    }

    @Test
    void aDisagreementOneToolNamesStandsWithThatToolAlone() throws Exception {
        // Harm: a person reads one failure as two, once with the tool and once without.
        twoPlugins();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        List.of(javaHome("/opt/" + plugin.name())),
                                        plugin.name().equals("other")
                                                ? List.of()
                                                : List.of(
                                                        new Tool(
                                                                "java",
                                                                "Java",
                                                                "25",
                                                                "already unavailable",
                                                                List.of(),
                                                                List.of("env.JAVA_HOME"))),
                                        List.of()));

        assertThat(answer.tools())
                .singleElement()
                .satisfies(tool -> assertThat(tool.failure()).contains("neither was taken"));
        assertThat(answer.failures()).isEmpty();
    }

    @Test
    void aProjectRuleRefusalFailsItsToolAlone() throws Exception {
        // Harm: a refused environment variable leaves a tool looking configured.
        plugin();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        List.of(
                                                new Finding(
                                                        Finding.Part.TOOLS,
                                                        "env.PATH",
                                                        "/opt/bin",
                                                        "build.xml",
                                                        1,
                                                        Finding.Origin.CHECKOUT,
                                                        false,
                                                        "")),
                                        List.of(
                                                new Tool(
                                                        "java",
                                                        "Java",
                                                        "25",
                                                        "",
                                                        List.of(),
                                                        List.of("env.PATH"))),
                                        List.of()));

        assertThat(answer.tools())
                .singleElement()
                .satisfies(
                        tool -> {
                            assertThat(tool.version()).isEmpty();
                            assertThat(tool.failure()).contains("env.PATH", "left out");
                        });
        assertThat(answer.failures()).isEmpty();
        assertThat(answer.notes()).noneMatch(text -> text.contains("env.PATH"));
    }

    @Test
    void aProjectRuleRefusalWithoutAToolIsAFailureApartFromRemarks() throws Exception {
        // Harm: a refusal disappears when the adapter did not associate a tool with its finding.
        plugin();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        List.of(
                                                new Finding(
                                                        Finding.Part.TOOLS,
                                                        "env.PATH",
                                                        "/opt/bin",
                                                        "build.xml",
                                                        1,
                                                        Finding.Origin.CHECKOUT,
                                                        false,
                                                        "")),
                                        List.of(),
                                        List.of()));

        assertThat(answer.tools()).isEmpty();
        assertThat(answer.failures()).singleElement().asString().contains("env.PATH", "left out");
        assertThat(answer.notes()).noneMatch(text -> text.contains("env.PATH"));
    }

    @Test
    void aRejectionAlreadyInTheToolsFailureIsNotRepeated() throws Exception {
        // Harm: a refusal repeated by the adapter becomes two failures for one discarded value.
        plugin();
        final Finding refused =
                new Finding(
                        Finding.Part.TOOLS,
                        "env.PATH",
                        "/opt/bin",
                        "build.xml",
                        1,
                        Finding.Origin.CHECKOUT,
                        false,
                        "");
        final org.fuin.porelo.app.account.ProjectProposal proposal =
                new org.fuin.porelo.app.account.ProjectProposal("shop", ORIGIN, null, null);
        proposal.add(
                "maven",
                new Detection(
                        new ProjectKind("java", "Java"), List.of(refused), List.of(), List.of()));
        proposal.answer();
        final String failure = proposal.notTaken().getFirst().text();

        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        List.of(refused),
                                        List.of(
                                                new Tool(
                                                        "java",
                                                        "Java",
                                                        "25",
                                                        failure,
                                                        List.of(),
                                                        List.of("env.PATH"))),
                                        List.of()));

        assertThat(answer.tools())
                .singleElement()
                .satisfies(
                        tool -> {
                            assertThat(tool.failure()).isEqualTo(failure);
                            assertThat(tool.version()).isEmpty();
                        });
        assertThat(answer.failures()).isEmpty();
    }

    @Test
    void allNewReportTextIsPrintable() throws Exception {
        // Harm: control characters from the checkout reach a window or terminal through metadata.
        plugin();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java\u001b", "Java\u0007"),
                                        List.of(javaHome("/opt/java")),
                                        List.of(
                                                new Tool(
                                                        "java\u001b",
                                                        "Java\u0007",
                                                        "25\r",
                                                        "failed\u001b",
                                                        List.of(
                                                                new ToolAsk(
                                                                        "25\u0007",
                                                                        "build\u001b.xml",
                                                                        1,
                                                                        Finding.Origin.CHECKOUT)),
                                                        List.of())),
                                        List.of(
                                                new Unplaced(
                                                        "build\u001b.xml",
                                                        2,
                                                        "unreadable\u0007",
                                                        true))));

        assertThat(answer.asMap().toString()).doesNotContain("\u001b", "\u0007", "\r");
        assertThat(answer.tools())
                .singleElement()
                .satisfies(
                        tool -> {
                            assertThat(tool.key()).isEqualTo("java?");
                            assertThat(tool.version()).isEqualTo("25?");
                        });
    }

    @Test
    void anotherAdaptersSuccessDoesNotHideAToolFailure() throws Exception {
        // Harm: merging by key or version alone hides the adapter that failed.
        twoPlugins();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        List.of(javaHome("/opt/java")),
                                        List.of(
                                                javaTool(
                                                        "25",
                                                        plugin.name().equals("other")
                                                                ? "unavailable"
                                                                : "",
                                                        "build.xml")),
                                        List.of()));

        assertThat(answer.tools())
                .extracting(FirstStart.Tool::failure)
                .containsExactly("", "unavailable");
    }

    @Test
    void equalKindsAndToolsKeepEveryDistinctAskOnce() throws Exception {
        // Harm: duplicate tools obscure which project files ask for the version.
        twoPlugins();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) -> {
                            final Tool tool = javaTool("25", "", plugin.name() + ".xml");
                            return new Detection(
                                    new ProjectKind("java", "Java"),
                                    List.of(javaHome("/opt/java")),
                                    List.of(tool, tool),
                                    List.of());
                        });

        assertThat(answer.kinds()).containsExactly(new ProjectKind("java", "Java"));
        assertThat(answer.tools())
                .singleElement()
                .satisfies(
                        tool ->
                                assertThat(tool.asks())
                                        .extracting(FirstStart.Ask::source)
                                        .containsExactly("maven.xml", "other.xml"));
    }

    @Test
    void aFailedLookupKeepsDetectsToolAndItsNotLookedUpFailure() throws Exception {
        // Harm: an unresolved tool looks set up after its lookup failed.
        plugin();
        final EcosystemDetector detector =
                new EcosystemDetector() {
                    @Override
                    public Detection detect(
                            InstalledEcosystems.Description plugin, Path directory, Path home) {
                        return new Detection(
                                new ProjectKind("java", "Java"),
                                List.of(),
                                List.of(
                                        new Tool(
                                                "java",
                                                "Java",
                                                "",
                                                "not looked up",
                                                List.of(),
                                                List.of())),
                                List.of());
                    }

                    @Override
                    public Optional<Resolution> resolve(
                            InstalledEcosystems.Description plugin,
                            Path directory,
                            Path home,
                            List<Finding> findings,
                            List<Tool> tools,
                            Map<String, String> proxies) {
                        lookups.incrementAndGet();
                        assertThat(findings).isEmpty();
                        assertThat(tools)
                                .singleElement()
                                .satisfies(
                                        tool ->
                                                assertThat(tool.failure())
                                                        .isEqualTo("not looked up"));
                        throw new IllegalArgumentException("bad reply");
                    }
                };
        final FirstStart.Answer answer =
                new FirstStartDetection(context, detector, new FirstStartDraft(context))
                        .detected(checkout, checkout, ORIGIN, Map.of());

        assertThat(lookups).hasValue(1);
        assertThat(answer.tools())
                .singleElement()
                .satisfies(
                        tool -> {
                            assertThat(tool.version()).isEmpty();
                            assertThat(tool.failure()).isEqualTo("not looked up");
                            assertThat(tool.asMap()).doesNotContainKey("version");
                        });
        assertThat(answer.failures()).anyMatch(text -> text.contains("could not look up"));
        assertThat(answer.notes()).isEmpty();
    }

    @Test
    void kindsToolsAndFailuresDoNotChangeTheHash() throws Exception {
        // Harm: informational adapter text invalidates approval of identical repository settings.
        plugin();
        final String hash = answered(counting(lookups)).hash();
        final FirstStart.Answer changed =
                answered(
                        (plugin, directory, home) ->
                                new Detection(
                                        new ProjectKind("java", "Java"),
                                        counting(lookups)
                                                .detect(plugin, directory, home)
                                                .findings(),
                                        List.of(
                                                new Tool(
                                                        "java",
                                                        "Java",
                                                        "",
                                                        "not looked up",
                                                        List.of(),
                                                        List.of())),
                                        List.of(new Unplaced("build.xml", 2, "unreadable", true))));

        assertThat(changed.hash()).isEqualTo(hash).isNotEmpty();
        assertThat(changed.failures()).anyMatch(text -> text.contains("unreadable"));
        assertThat(changed.notes()).noneMatch(text -> text.contains("unreadable"));
    }

    private static Detection withReports(final List<Finding> findings) {
        return new Detection(
                new ProjectKind("java", "Java"),
                findings,
                List.of(new Tool("java", "Java", "", "not looked up", List.of(), List.of())),
                List.of(
                        new Unplaced("build.xml", 2, "unreadable", true),
                        new Unplaced("build.xml", 3, "a remark", false)));
    }

    private static void retained(final FirstStart.Answer answer) {
        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.NOTHING_RECOGNIZED);
        assertThat(answer.kinds()).containsExactly(new ProjectKind("java", "Java"));
        assertThat(answer.tools())
                .singleElement()
                .satisfies(tool -> assertThat(tool.failure()).isEqualTo("not looked up"));
        assertThat(answer.failures()).anyMatch(text -> text.contains("unreadable"));
        assertThat(answer.notes())
                .anyMatch(text -> text.contains("a remark"))
                .noneMatch(text -> text.contains("unreadable") || text.contains("not looked up"));
    }

    @Test
    void anEmptyDraftKeepsReportsApartFromRemarks() throws Exception {
        // Harm: no settings placed means a recognized tool and its failure disappear.
        plugin();
        retained(answered((plugin, directory, home) -> withReports(List.of())));
    }

    @Test
    void anInvalidDraftKeepsReportsApartFromRemarks() throws Exception {
        // Harm: refusing the file hides the adapter's earlier diagnostic.
        plugin();
        final FirstStart.Answer answer =
                answered(
                        (plugin, directory, home) ->
                                withReports(
                                        List.of(
                                                new Finding(
                                                        Finding.Part.RULES,
                                                        "host.bad host",
                                                        "yes",
                                                        "build.xml",
                                                        1,
                                                        Finding.Origin.CHECKOUT,
                                                        false,
                                                        ""))));
        retained(answer);
        assertThat(answer.failures()).anyMatch(text -> text.contains("makes no repository file"));
        assertThat(answer.notes()).noneMatch(text -> text.contains("makes no repository file"));
    }

    @Test
    void anUnreadableOwnFileKeepsReportsApartFromRemarks() throws Exception {
        // Harm: failing to read the own file replaces the diagnostics already gathered.
        plugin();
        Files.createDirectory(checkout.resolve(".porelo.yml"));
        final FirstStart.Answer answer =
                answered((plugin, directory, home) -> withReports(List.of(javaHome("/opt/java"))));
        retained(answer);
        assertThat(answer.failures()).anyMatch(text -> text.contains(".porelo.yml"));
        assertThat(answer.notes()).noneMatch(text -> text.contains(".porelo.yml"));
    }

    @Test
    void aRefusedAdapterIsAFailureEvenWhenNoAdapterCanBeUsed() throws Exception {
        // Harm: an unusable installation reads as an informational remark.
        plugin();
        final Path executable =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rw-------"));
        final FirstStart.Answer answer = answered(counting(lookups));
        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.NO_PLUGIN);
        assertThat(answer.failures()).anyMatch(text -> text.contains("maven is not used"));
        assertThat(answer.notes()).isEmpty();
    }

    @Test
    void anUnlistableAdapterDirectoryIsAFailure() throws Exception {
        // Harm: failure to list installed adapters reads as an empty successful detection.
        final Path adapters = context.paths().adapterRoots().getFirst();
        Files.createDirectories(adapters.getParent());
        Files.writeString(adapters, "not a directory");
        final FirstStart.Answer answer = answered(counting(lookups));
        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.NO_PLUGIN);
        assertThat(answer.failures()).hasSize(1);
        assertThat(answer.notes()).isEmpty();
    }

    @Test
    void aFailedOrUnreadableAdapterIsNeverARemark() throws Exception {
        // Harm: one adapter's failure is lost beside another's recognized tool.
        twoPlugins();
        for (final boolean unreadable : List.of(false, true)) {
            final FirstStart.Answer answer =
                    answered(
                            (plugin, directory, home) -> {
                                if (plugin.name().equals("other")) {
                                    if (unreadable) {
                                        throw new org.fuin.porelo.ecosystem.api.EcosystemRefused(
                                                org.fuin.porelo.ecosystem.api.EcosystemRefused
                                                        .Reason.UNREADABLE,
                                                "cannot read");
                                    }
                                    throw new org.fuin.porelo.ecosystem.api.EcosystemException(
                                            "broke");
                                }
                                return withReports(List.of(javaHome("/opt/java")));
                            });
            assertThat(answer.failures()).anyMatch(text -> text.startsWith("other "));
            assertThat(answer.notes()).noneMatch(text -> text.startsWith("other "));
            assertThat(answer.tools()).hasSize(1);
        }
    }

    @Test
    void everyFailureIsSaidOnceBeforeTheQuestionWithAndWithoutNotes() throws Exception {
        // Harm: the short question hides failures, or full output repeats them as notes.
        twoPlugins();
        for (final boolean notes : List.of(false, true)) {
            final java.io.StringWriter said = new java.io.StringWriter();
            final FirstStart first =
                    new FirstStart(
                            context,
                            (plugin, directory, home) ->
                                    new Detection(
                                            new ProjectKind("java", "Java"),
                                            List.of(javaHome("/opt/java")),
                                            List.of(javaTool("", "tool unavailable", "build.xml")),
                                            List.of(
                                                    new Unplaced(
                                                            "build.xml",
                                                            2,
                                                            "file unreadable",
                                                            true))));
            final java.util.concurrent.atomic.AtomicBoolean asked =
                    new java.util.concurrent.atomic.AtomicBoolean();
            final org.fuin.porelo.app.account.Offer offer =
                    new org.fuin.porelo.app.account.Offer(
                            question -> {
                                assertThat(said.toString())
                                        .containsOnlyOnce("Java: tool unavailable")
                                        .containsOnlyOnce("maven: build.xml:2: file unreadable")
                                        .containsOnlyOnce("other: build.xml:2: file unreadable");
                                asked.set(true);
                                return "n";
                            },
                            false,
                            false,
                            new java.io.PrintWriter(said));
            new FirstStartAtTerminal(first, new java.io.PrintWriter(said), false)
                    .withNotes(notes)
                    .choose(checkout, offer, "");
            assertThat(asked).isTrue();
            assertThat(said.toString()).containsOnlyOnce("Java: tool unavailable");
        }
    }

    @Test
    void failuresAreSaidOnceEvenWhenNoDraftCanBeProposed() throws Exception {
        // Harm: an early return hides failures because there is no question to render.
        plugin();
        for (final boolean notes : List.of(false, true)) {
            final java.io.StringWriter said = new java.io.StringWriter();
            final FirstStart first =
                    new FirstStart(context, (plugin, directory, home) -> withReports(List.of()));
            new FirstStartAtTerminal(first, new java.io.PrintWriter(said), false)
                    .withNotes(notes)
                    .choose(checkout, null, "");
            assertThat(said.toString())
                    .containsOnlyOnce("Java: not looked up")
                    .containsOnlyOnce("maven: build.xml:2: unreadable");
        }
    }

    @Test
    void aQuestionAskedAgainThroughTheSameProxyLooksNothingUpAgain() throws Exception {
        plugin();
        final FirstStartDetection detection = detection();

        final FirstStart.Answer first = detection.detected(checkout, checkout, ORIGIN, Map.of());
        detection.detected(checkout, checkout, ORIGIN, Map.of());

        assertThat(first.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(lookups).as("kept for the same question").hasValue(1);

        detection.detected(checkout, checkout, ORIGIN, Map.of("http_proxy", PROXY));
        assertThat(lookups).as("another proxy is another lookup").hasValue(2);

        detection.forgetLookup(checkout.resolve(FirstStartDraft.REPOSITORY_FILE));
        detection.detected(checkout, checkout, ORIGIN, Map.of());
        assertThat(lookups).as("an answered question's lookup is gone").hasValue(3);
    }

    private static Finding container(final String key, final String value, final int line) {
        return new Finding(
                Finding.Part.TOOLS,
                key,
                value,
                "DbTest.java",
                line,
                Finding.Origin.CHECKOUT,
                value.isEmpty(),
                "");
    }

    @Test
    void theQuestionShowsEachContainerImageAndOnceHowToWriteOneNotRead() throws Exception {
        plugin();
        final EcosystemDetector detector =
                finding(
                        lookups,
                        List.of(
                                container("container.strangers/tool:1", "strangers/tool:1", 4),
                                container("container", "", 7),
                                container("container", "", 9)));
        for (final boolean notes : new boolean[] {false, true}) {
            final java.io.StringWriter said = new java.io.StringWriter();

            new FirstStartAtTerminal(
                            new FirstStart(context, detector), new java.io.PrintWriter(said), false)
                    .withNotes(notes)
                    .choose(checkout, null, "");

            assertThat(said.toString())
                    .as("said before a yes allows it, with notes: " + notes)
                    .contains("container image", "strangers/tool:1")
                    .contains("DbTest.java:7, DbTest.java:9")
                    .containsOnlyOnce("containers:");
        }
    }

    @Test
    void theQuestionShowsTheViewItsYesAllowsAndTheDraftHoldsIt() throws Exception {
        plugin();

        final FirstStart.Answer answer =
                answered(
                        finding(
                                lookups,
                                List.of(
                                        new Finding(
                                                Finding.Part.VIEW,
                                                "browser",
                                                "true",
                                                "package.json",
                                                3,
                                                Finding.Origin.CHECKOUT,
                                                false,
                                                "it serves pages"))));

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(answer.file()).contains("view:\n  browser: true\n");
        assertThat(answer.found())
                .containsExactly(
                        new FirstStart.Found(
                                "view", "browser: true", "package.json", false, "it serves pages"));
        assertThat(answer.tools()).isEmpty();
    }

    @Test
    void noQuestionNobodyAnswersLooksAnythingUp() throws Exception {
        plugin();

        final FirstStart.Answer answer = detection().detected(checkout, checkout, ORIGIN, null);

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(lookups).hasValue(0);
    }

    @Test
    void withoutAPluginThereIsNothingToAsk() {
        final FirstStart.Answer answer = detection().detected(checkout, checkout, ORIGIN, Map.of());

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.NO_PLUGIN);
        assertThat(lookups).hasValue(0);
    }

    @Test
    void oneFirstStartLimitsItsDetectorOnceAndItsYesMeetsItsOwnLookup() throws Exception {
        plugin();
        final AtomicInteger limited = new AtomicInteger();
        final AtomicInteger unlimited = new AtomicInteger();
        final EcosystemDetector inner = counting(lookups);
        final EcosystemDetector outer =
                new EcosystemDetector() {
                    @Override
                    public Detection detect(
                            final InstalledEcosystems.Description plugin,
                            final Path directory,
                            final Path home) {
                        unlimited.incrementAndGet();
                        return new Detection(
                                new ProjectKind("test", "Test"), List.of(), List.of(), List.of());
                    }

                    @Override
                    public Optional<Resolution> resolve(
                            final InstalledEcosystems.Description plugin,
                            final Path directory,
                            final Path home,
                            final List<Finding> findings,
                            final List<Tool> tools,
                            final Map<String, String> proxies) {
                        unlimited.incrementAndGet();
                        return Optional.empty();
                    }

                    @Override
                    public EcosystemDetector limitedBy(
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        limited.incrementAndGet();
                        return inner;
                    }
                };

        final FirstStart asking = new FirstStart(context, outer);
        final FirstStart.Answer asked = asking.look(checkout, Map.of());

        assertThat(asking.confirm(checkout, asked.hash(), Map.of())).isEqualTo(DefaultProject.NAME);
        assertThat(lookups).as("the yes took the question's own lookup").hasValue(1);
        assertThat(limited).as("limited once, as it is made").hasValue(1);
        assertThat(unlimited).as("the detector as given is never asked").hasValue(0);
        assertThat(FirstStart.class.getDeclaredFields())
                .as("no second, unlimited detector kept beside the detection")
                .noneMatch(field -> EcosystemDetector.class.isAssignableFrom(field.getType()));
    }
}
