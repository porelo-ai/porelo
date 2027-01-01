package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.io.StringReader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.fuin.porelo.architecture.planted.PlantedModuleUse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Every module's main bytecode uses only its own packages and those of its direct pom dependencies.
 *
 * <p>A compile-time constant is inlined and leaves no dependency edge. The pom comparison checks
 * declared dependencies and the compiler checks availability; an inlined use through a transitive
 * dependency can escape both. Reflection and ServiceLoader edges are not relations judged here.
 */
class ModuleRelationsTest {

    private static final String PREFIX = "org.fuin.porelo";

    private static final String CORE = PREFIX + ".core.credential..";

    private static final Module CORE_MODULE =
            module("core", "porelo-core", "porelo-contracts-base");

    private static final Module CORE_PROCESS_MODULE =
            module(
                    "core-process",
                    "porelo-core-process",
                    "porelo-contracts-base",
                    "porelo-contracts-http",
                    "porelo-telemetry",
                    "porelo-forge-http",
                    "porelo-wire");

    private static final String TEST_SUPPORT = PREFIX + ".app.testsupport..";

    private static final Set<String> TOOLS = Set.of("acceptance/legs", "dist/package-check");

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^{}]+)}");

    private static final Module TEST_SUPPORT_POM =
            module(
                    "apps/app-test-support",
                    "porelo-app-test-support",
                    "porelo-core-process",
                    "porelo-runtime",
                    "porelo-shield",
                    "porelo-app-account",
                    "porelo-app-kernel",
                    "porelo-app-base",
                    "porelo-app-organization",
                    "porelo-testing",
                    "porelo-wire");

    // These packages belong to other repositories, whose own module relations live there.
    private static final Map<String, String> EXTERNAL =
            Map.of(
                    "porelo-contracts-base", PREFIX + ".contracts.base..",
                    "porelo-contracts-http", PREFIX + ".contracts.http..",
                    "porelo-contracts-daemon", PREFIX + ".contracts.daemon..",
                    "porelo-contracts-adapter", PREFIX + ".contracts.adapter..",
                    "porelo-contracts-messaging", PREFIX + ".contracts.messaging..",
                    "porelo-telemetry", PREFIX + ".telemetry..",
                    "porelo-forge-http", PREFIX + ".forge.http..",
                    "porelo-machines", PREFIX + ".machines..",
                    "porelo-json", PREFIX + ".json..",
                    "porelo-pinned-rule", PREFIX + ".pinned..");

    private static final Map<String, String> EXCLUDED =
            Map.ofEntries(
                    Map.entry(".", "Root reactor; no main Java classes"),
                    Map.entry("bom", "Dependency management; no main Java classes"),
                    Map.entry("agents", "Grouping pom; no main Java classes"),
                    Map.entry("apps", "Grouping pom; no main Java classes"),
                    Map.entry("build", "Grouping pom; no main Java classes"),
                    Map.entry("builds", "Grouping pom; no main Java classes"),
                    Map.entry("ecosystems", "Grouping pom; no main Java classes"),
                    Map.entry("organization", "Grouping pom; no main Java classes"),
                    Map.entry("acceptance", "Grouping pom; no main Java classes"),
                    Map.entry("dist", "Grouping pom; no main Java classes"),
                    Map.entry("acceptance/suite", "Cucumber tests; no main Java classes"),
                    Map.entry("architecture-tests", "Architecture tests; no main Java classes"),
                    Map.entry("docs-check", "Document tests; no main Java classes"),
                    Map.entry("ci-check", "Build checks; no main Java classes"),
                    Map.entry("dist/dist-check", "Package tests; no main Java classes"),
                    Map.entry("dist/dist-client", "Client packaging pom; no main Java classes"),
                    Map.entry("dist/dist-deb", "Debian packaging pom; no main Java classes"),
                    Map.entry("dist/dist-rpm", "RPM packaging pom; no main Java classes"),
                    Map.entry("dist/dist-setup", "Setup scripts; no main Java classes"),
                    Map.entry(
                            "apps/app-test-support",
                            "TestSupportBoundariesTest guards it; TestSupportAbsentTest excludes"
                                    + " it"));

    private static final String WIRE = PREFIX + ".wire";

    /**
     * Keys of classes another module's jar holds in a shared package; '#' is in no package name.
     */
    private static final String TASK_RECORDS = WIRE + "#task-records";

    private static final String HOST_FILES = WIRE + "#host-files";

    /** porelo-wire-adapter's root classes, in wire's own package. */
    private static final String WIRE_ADAPTER_ROOT = WIRE + "#wire-adapter";

    private static final Module WIRE_ADAPTER_MODULE =
            module(
                    "wire-adapter",
                    "porelo-wire-adapter",
                    "porelo-contracts-base",
                    "porelo-contracts-http",
                    "porelo-contracts-adapter",
                    "porelo-wire");

    /**
     * The top-level classes of a shared package, by the key of the module that holds them; nested
     * classes follow.
     */
    private static final Map<String, Set<String>> SPLIT =
            Map.of(
                    TASK_RECORDS,
                    Set.of(
                            "TaskProfile",
                            "TaskMode",
                            "GrantedNames",
                            "CredentialShapes",
                            "ViewKind",
                            "Waiting",
                            "WhenSettled"),
                    HOST_FILES,
                    Set.of("AppArmorProfile", "RootOwnedFile", "RootOwnedAuthority"),
                    WIRE_ADAPTER_ROOT,
                    Set.of("AdapterWords", "ChosenEnvironment", "BuildFields"));

    private static final Map<String, Module> MODULES =
            Map.ofEntries(
                    Map.entry(
                            "org.fuin.porelo.acceptance..",
                            module(
                                    "acceptance/kit",
                                    "porelo-acceptance-kit",
                                    "porelo-contracts-base",
                                    "porelo-machines",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.legs..",
                            module("acceptance/legs", "porelo-acceptance-legs", "porelo-machines")),
                    Map.entry(
                            "org.fuin.porelo.agent.api..",
                            module(
                                    "agents/api",
                                    "porelo-agent-api",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-adapter",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.agent.impl.stub..",
                            module(
                                    "agents/stub",
                                    "porelo-agent-stub",
                                    "porelo-contracts-base",
                                    "porelo-agent-api",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.agent.support..",
                            module(
                                    "agents/support",
                                    "porelo-agent-support",
                                    "porelo-contracts-base",
                                    "porelo-agent-api",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.app",
                            module(
                                    "apps/app",
                                    "porelo-app",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-telemetry",
                                    "porelo-organization-git-tree",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-mailbox",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-base",
                                    "porelo-app-identity",
                                    "porelo-app-model",
                                    "porelo-app-export",
                                    "porelo-app-agents",
                                    "porelo-app-vault",
                                    "porelo-app-organization",
                                    "porelo-app-messaging",
                                    "porelo-app-egress",
                                    "porelo-app-task",
                                    "porelo-app-project",
                                    "porelo-app-gate",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api",
                                    "porelo-build-api",
                                    "porelo-ecosystem-api",
                                    "porelo-organization-access")),
                    Map.entry(
                            "org.fuin.porelo.app.account..",
                            module(
                                    "apps/app-account",
                                    "porelo-app-account",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-vault",
                                    "porelo-organization-access",
                                    "porelo-organization-forge",
                                    "porelo-host-files",
                                    "porelo-organization-api",
                                    "porelo-build-api",
                                    "porelo-forge-http",
                                    "porelo-ecosystem-api")),
                    Map.entry(
                            "org.fuin.porelo.app.agents..",
                            module(
                                    "apps/app-agents",
                                    "porelo-app-agents",
                                    "porelo-contracts-base",
                                    "porelo-forge-http",
                                    "porelo-app-kernel",
                                    "porelo-app-cli",
                                    "porelo-app-base",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.base..",
                            module(
                                    "apps/app-base",
                                    "porelo-app-base",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-vault",
                                    "porelo-supervisor",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.cli..",
                            module(
                                    "apps/app-cli",
                                    "porelo-app-cli",
                                    "porelo-contracts-base",
                                    "porelo-contracts-daemon",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-app-account",
                                    "porelo-vault",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.app.egress..",
                            module(
                                    "apps/app-egress",
                                    "porelo-app-egress",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-cli",
                                    "porelo-app-base",
                                    "porelo-app-model",
                                    "porelo-app-agents",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-task-records",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.export..",
                            module(
                                    "apps/app-export",
                                    "porelo-app-export",
                                    "porelo-contracts-base",
                                    "porelo-telemetry",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-cli",
                                    "porelo-app-base",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.app.gate..",
                            module(
                                    "apps/app-gate",
                                    "porelo-app-gate",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-base",
                                    "porelo-app-model",
                                    "porelo-app-messaging",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-task-records",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api",
                                    "porelo-build-api")),
                    Map.entry(
                            "org.fuin.porelo.app.certify..",
                            module(
                                    "apps/app-certify",
                                    "porelo-app-certify",
                                    "porelo-app-account",
                                    "porelo-app-identity",
                                    "porelo-contracts-base",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-organization-api",
                                    "porelo-vault",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.app.identity..",
                            module(
                                    "apps/app-identity",
                                    "porelo-app-identity",
                                    "porelo-app-account",
                                    "porelo-core-process",
                                    "porelo-contracts-base",
                                    "porelo-organization-api",
                                    "porelo-organization-access",
                                    "porelo-vault",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.app.kernel..",
                            module(
                                    "apps/app-kernel",
                                    "porelo-app-kernel",
                                    "porelo-app-account",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire-adapter",
                                    "porelo-vault",
                                    "porelo-shield",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.mailbox..",
                            module(
                                    "apps/app-mailbox",
                                    "porelo-app-mailbox",
                                    "porelo-contracts-base",
                                    "porelo-contracts-messaging",
                                    "porelo-app-kernel",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.messaging..",
                            module(
                                    "apps/app-messaging",
                                    "porelo-app-messaging",
                                    "porelo-contracts-base",
                                    "porelo-contracts-daemon",
                                    "porelo-contracts-http",
                                    "porelo-contracts-messaging",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-mailbox",
                                    "porelo-app-cli",
                                    "porelo-app-base",
                                    "porelo-app-model",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-task-records",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.model..",
                            module(
                                    "apps/app-model",
                                    "porelo-app-model",
                                    "porelo-contracts-base",
                                    "porelo-forge-http",
                                    "porelo-organization-api",
                                    "porelo-organization-access",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-mailbox",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-base",
                                    "porelo-build-api",
                                    "porelo-ecosystem-api",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-task-records",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.organization..",
                            module(
                                    "apps/app-organization",
                                    "porelo-app-organization",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-ecosystem-api",
                                    "porelo-app-account",
                                    "porelo-organization-api",
                                    "porelo-organization-access",
                                    "porelo-build-api",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-vault",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.app.project..",
                            module(
                                    "apps/app-project",
                                    "porelo-app-project",
                                    "porelo-contracts-base",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-mailbox",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-base",
                                    "porelo-app-identity",
                                    "porelo-app-model",
                                    "porelo-app-agents",
                                    "porelo-app-messaging",
                                    "porelo-app-task",
                                    "porelo-app-vault",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-build-api",
                                    "porelo-wire-adapter",
                                    "porelo-supervisor",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.signing..",
                            module(
                                    "apps/app-signing",
                                    "porelo-app-signing",
                                    "porelo-app-account",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-vault")),
                    Map.entry(
                            "org.fuin.porelo.app.task..",
                            module(
                                    "apps/app-task",
                                    "porelo-app-task",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-forge-http",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-task-state",
                                    "porelo-app-mailbox",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-base",
                                    "porelo-app-identity",
                                    "porelo-app-certify",
                                    "porelo-app-model",
                                    "porelo-app-export",
                                    "porelo-app-agents",
                                    "porelo-app-vault",
                                    "porelo-organization-access",
                                    "porelo-app-messaging",
                                    "porelo-app-egress",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-task-records",
                                    "porelo-host-files",
                                    "porelo-containers",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api",
                                    "porelo-build-api",
                                    "porelo-ecosystem-api",
                                    "porelo-organization-api")),
                    Map.entry(
                            "org.fuin.porelo.app.taskstate..",
                            module(
                                    "apps/app-task-state",
                                    "porelo-app-task-state",
                                    "porelo-contracts-base",
                                    "porelo-app-base",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-mailbox",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-host-files",
                                    "porelo-task-records",
                                    "porelo-runtime",
                                    "porelo-vault",
                                    "porelo-shield",
                                    "porelo-gate",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.app.vault..",
                            module(
                                    "apps/app-vault",
                                    "porelo-app-vault",
                                    "porelo-contracts-base",
                                    "porelo-forge-http",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-cli",
                                    "porelo-app-signing",
                                    "porelo-app-base",
                                    "porelo-app-identity",
                                    "porelo-app-model",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-host-files",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-clearance",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-supervisor",
                                    "porelo-agent-api",
                                    "porelo-build-api",
                                    "porelo-organization-api")),
                    Map.entry(
                            "org.fuin.porelo.cpucheck..",
                            module("build/cpu-check", "porelo-cpu-check")),
                    Map.entry(
                            "org.fuin.porelo.ffmcheck..",
                            module("build/ffm-check", "porelo-ffm-check", "porelo-contracts-base")),
                    Map.entry(
                            "org.fuin.porelo.build.api..",
                            module(
                                    "builds/api",
                                    "porelo-build-api",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-adapter",
                                    "porelo-contracts-messaging",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.build.stub..",
                            module(
                                    "builds/stub",
                                    "porelo-build-stub",
                                    "porelo-contracts-base",
                                    "porelo-build-api",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.clearance..",
                            module(
                                    "clearance",
                                    "porelo-clearance",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-wire")),
                    Map.entry("org.fuin.porelo.core", CORE_MODULE),
                    Map.entry("org.fuin.porelo.core.project", CORE_MODULE),
                    Map.entry(
                            "org.fuin.porelo.containers..",
                            module(
                                    "containers",
                                    "porelo-containers",
                                    "porelo-contracts-base",
                                    "porelo-core-process",
                                    "porelo-supervisor",
                                    "porelo-wire")),
                    Map.entry("org.fuin.porelo.core.credential..", CORE_MODULE),
                    Map.entry(
                            "org.fuin.porelo.core.project.file..",
                            module(
                                    "core-file",
                                    "porelo-core-file",
                                    "porelo-contracts-base",
                                    "porelo-core")),
                    Map.entry("org.fuin.porelo.core.archive..", CORE_PROCESS_MODULE),
                    Map.entry("org.fuin.porelo.core.process..", CORE_PROCESS_MODULE),
                    Map.entry("org.fuin.porelo.core.hardening..", CORE_PROCESS_MODULE),
                    Map.entry("org.fuin.porelo.core.net..", CORE_PROCESS_MODULE),
                    Map.entry("org.fuin.porelo.core.config..", CORE_PROCESS_MODULE),
                    Map.entry("org.fuin.porelo.core.feature..", CORE_PROCESS_MODULE),
                    Map.entry(
                            "org.fuin.porelo.daemon..",
                            module(
                                    "daemon",
                                    "porelod",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-telemetry",
                                    "porelo-forge-http",
                                    "porelo-app",
                                    "porelo-agent-api",
                                    "porelo-app-export",
                                    "porelo-app-agents",
                                    "porelo-app-base",
                                    "porelo-app-identity",
                                    "porelo-app-certify",
                                    "porelo-app-cli",
                                    "porelo-app-egress",
                                    "porelo-app-gate",
                                    "porelo-app-account",
                                    "porelo-app-kernel",
                                    "porelo-app-mailbox",
                                    "porelo-app-messaging",
                                    "porelo-app-model",
                                    "porelo-app-organization",
                                    "porelo-app-project",
                                    "porelo-app-signing",
                                    "porelo-app-task",
                                    "porelo-app-task-state",
                                    "porelo-app-vault",
                                    "porelo-build-api",
                                    "porelo-clearance",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-ecosystem-api",
                                    "porelo-gate",
                                    "porelo-runtime",
                                    "porelo-shield",
                                    "porelo-vault",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-task-records")),
                    Map.entry(
                            "org.fuin.porelo.packagecheck..",
                            module(
                                    "dist/package-check",
                                    "porelo-dist-package-check",
                                    "porelo-json",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.ecosystem.api..",
                            module(
                                    "ecosystems/api",
                                    "porelo-ecosystem-api",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-adapter",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.ecosystem.stub..",
                            module(
                                    "ecosystems/stub",
                                    "porelo-ecosystem-stub",
                                    "porelo-contracts-base",
                                    "porelo-ecosystem-api",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.gate..",
                            module(
                                    "gate",
                                    "porelo-gate",
                                    "porelo-contracts-base",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-task-records",
                                    "porelo-build-api")),
                    Map.entry(
                            "org.fuin.porelo.hooks..",
                            module(
                                    "hooks",
                                    "porelo-hooks",
                                    "porelo-contracts-base",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.client..",
                            module(
                                    "client",
                                    "porelo-client",
                                    "porelo-app-account",
                                    "porelo-app-cli",
                                    "porelo-app-identity",
                                    "porelo-app-certify",
                                    "porelo-app-organization",
                                    "porelo-organization-access",
                                    "porelo-organization-git-tree",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-vault",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.host..",
                            module(
                                    "host",
                                    "porelo-host",
                                    "porelo-contracts-base",
                                    "porelo-build-api",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-wire-adapter",
                                    "porelo-host-files")),
                    Map.entry(
                            "org.fuin.porelo.organization.access..",
                            module(
                                    "organization/access",
                                    "porelo-organization-access",
                                    "porelo-organization-api",
                                    "porelo-core",
                                    "porelo-core-process")),
                    Map.entry(
                            "org.fuin.porelo.organization",
                            module("organization/api", "porelo-organization-api", "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.organization.contract..",
                            module(
                                    "organization/contract",
                                    "porelo-organization-contract",
                                    "porelo-organization-api")),
                    Map.entry(
                            "org.fuin.porelo.organization.forge..",
                            module(
                                    "organization/forge",
                                    "porelo-organization-forge",
                                    "porelo-organization-api",
                                    "porelo-build-api",
                                    "porelo-contracts-http",
                                    "porelo-wire",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.organization.gittree..",
                            module(
                                    "organization/git-tree",
                                    "porelo-organization-git-tree",
                                    "porelo-contracts-base",
                                    "porelo-organization-api",
                                    "porelo-organization-access",
                                    "porelo-vault",
                                    "porelo-core",
                                    "porelo-core-file",
                                    "porelo-core-process",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.runtime..",
                            module(
                                    "runtime",
                                    "porelo-runtime",
                                    "porelo-contracts-base",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire")),
                    Map.entry(
                            "org.fuin.porelo.shield..",
                            module(
                                    "shield",
                                    "porelo-shield",
                                    "porelo-contracts-base",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-runtime")),
                    Map.entry(
                            "org.fuin.porelo.supervisor..",
                            module(
                                    "supervisor",
                                    "porelo-supervisor",
                                    "porelo-contracts-base",
                                    "porelo-telemetry",
                                    "porelo-forge-http",
                                    "porelo-core",
                                    "porelo-core-process",
                                    "porelo-wire",
                                    "porelo-vault",
                                    "porelo-gate",
                                    "porelo-clearance",
                                    "porelo-agent-api")),
                    Map.entry(
                            "org.fuin.porelo.testing..",
                            module(
                                    "testing",
                                    "porelo-testing",
                                    "porelo-contracts-base",
                                    "porelo-contracts-http",
                                    "porelo-contracts-daemon",
                                    "porelo-core-process",
                                    "porelo-telemetry",
                                    "porelo-wire-adapter")),
                    Map.entry(
                            "org.fuin.porelo.vault..",
                            module(
                                    "vault",
                                    "porelo-vault",
                                    "porelo-contracts-base",
                                    "porelo-forge-http",
                                    "porelo-core-process",
                                    "porelo-wire")),
                    Map.entry(WIRE, module("wire", "porelo-wire", "porelo-contracts-base")),
                    Map.entry(WIRE + ".adapter..", WIRE_ADAPTER_MODULE),
                    Map.entry(WIRE_ADAPTER_ROOT, WIRE_ADAPTER_MODULE),
                    Map.entry(
                            TASK_RECORDS,
                            module(
                                    "task-records",
                                    "porelo-task-records",
                                    "porelo-contracts-base",
                                    "porelo-wire")),
                    Map.entry(
                            HOST_FILES, module("host-files", "porelo-host-files", "porelo-wire")));

    @Test
    void everyModuleUsesOnlyItsOwnAndItsDirectDependenciesPackages() {
        final JavaClasses imported = mainClasses();
        assertCovered(imported);
        assertImports(imported);
        MODULES.forEach(
                (key, module) -> {
                    if (active(module) || imported.stream().anyMatch(ownedBy(key))) {
                        dependencies(key, module, ownedBy(key)).check(imported);
                    }
                });
    }

    @Test
    void everyMappedPackageHoldsMainClassesWithoutTestFixtures() {
        final JavaClasses imported = mainClasses();
        assertImports(imported);
        assertThat(imported.stream().map(JavaClass::getName))
                .as("main imports exclude this module's planted classes")
                .doesNotContain(
                        PlantedModuleUse.class.getName(),
                        PREFIX + ".app.kernel.PlantedKernelAdapter");
    }

    @Test
    void everyImportedClassHasExactlyOneOwningModule() {
        assertCovered(mainClasses());
    }

    @Test
    void aClassUsingAnUndeclaredLibraryIsNamed() {
        assertThatThrownBy(
                        () ->
                                dependencies(
                                                CORE,
                                                MODULES.get(CORE),
                                                DescribedPredicate.describe(
                                                        "the planted core class",
                                                        type ->
                                                                type.isEquivalentTo(
                                                                        PlantedModuleUse.class)))
                                        .check(withPlanted()))
                .as("the planted core class reaches the undeclared vault module")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedModuleUse.class.getName())
                .hasMessageContaining("org.fuin.porelo.vault.VaultEntry");
    }

    @Test
    void aClassOutsideEveryMappedPackageIsNamed() {
        assertThatThrownBy(() -> assertCovered(withPlanted()))
                .as("a new package cannot escape the map")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedModuleUse.class.getName());
    }

    @Test
    void anEmptyImportNamesTheMissingModule() {
        assertThatThrownBy(
                        () ->
                                assertImport(
                                        CORE,
                                        MODULES.get(CORE),
                                        new ClassFileImporter().importClasses(String.class)))
                .as("a module missing from the class path must fail before an empty rule passes")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("main classes of core")
                .hasMessageContaining(CORE);
    }

    @Test
    void nestedPackagesBelongToTheirOwnModuleAndUnknownAppPackagesAreRefused() {
        assertThat(owner(PREFIX + ".app.base"))
                .as("the base module is not part of the composing app")
                .contains(PREFIX + ".app.base..");
        assertThat(owner(PREFIX + ".organization.access"))
                .as("access is not part of the organization API")
                .contains(PREFIX + ".organization.access..");
        assertThat(owner(PREFIX + ".core.project.file"))
                .as("the file format is not part of the records' module")
                .contains(PREFIX + ".core.project.file..");
        assertThat(owner(PREFIX + ".core.project"))
                .as("the records keep their own package")
                .contains(PREFIX + ".core.project");
        assertThat(owner(PREFIX + ".app.xyz"))
                .as("the app package must not swallow a new module")
                .isEmpty();
    }

    @Test
    void theExactOrganizationKeyDoesNotCaptureTheGitTreeModule() {
        final JavaClasses imported = mainClasses();
        final var organization = ownedBy(PREFIX + ".organization");
        assertThat(organization.test(imported.get(PREFIX + ".organization.Organization")))
                .as("the exact organization key selects its own main classes")
                .isTrue();
        assertThat(organization.test(imported.get(PREFIX + ".organization.gittree.TreeRepository")))
                .as("the exact API key must not select a nested module's class")
                .isFalse();
        assertThat(owner(PREFIX + ".organization.gittree"))
                .as("the nested class is judged by the git-tree module")
                .contains(PREFIX + ".organization.gittree..");
    }

    @Test
    void noRecursivePackagePatternContainsAnotherModulesPackage() {
        for (final String key : MODULES.keySet()) {
            if (key.endsWith("..")) {
                // A class set lies in another module's package by design; owner(JavaClass) judges
                // it.
                assertThat(
                                MODULES.keySet().stream()
                                        .filter(other -> !other.equals(key))
                                        .filter(other -> !SPLIT.containsKey(other)))
                        .as("%s must not admit another module's packages", key)
                        .noneMatch(other -> matches(key, basePackage(other)));
            }
        }
    }

    @Test
    void theMapEqualsEveryModulesDirectPomDependencies() throws Exception {
        final Path root = RepositoryFiles.root();
        for (final Module module : pomModules()) {
            assertThat(
                            text(
                                    read(root.resolve(module.path()).resolve("pom.xml"))
                                            .getDocumentElement(),
                                    "artifactId",
                                    ""))
                    .as("artifactId of %s", module.path())
                    .isEqualTo(module.artifact());
            assertDependencies(
                    module.path(),
                    module.dependencies(),
                    directDependencies(
                            read(root.resolve(module.path()).resolve("pom.xml")), module.path()));
        }
    }

    @Test
    void oneModuleUnderSeveralKeysIsOneRecord() {
        final Map<String, Set<Module>> byArtifact = new HashMap<>();
        final Map<String, Set<Module>> byPath = new HashMap<>();
        for (final Module module : MODULES.values()) {
            byArtifact.computeIfAbsent(module.artifact(), any -> new HashSet<>()).add(module);
            byPath.computeIfAbsent(module.path(), any -> new HashSet<>()).add(module);
        }
        assertThat(byArtifact)
                .as("keys that name one artifact name one module")
                .allSatisfy((artifact, modules) -> assertThat(modules).hasSize(1));
        assertThat(byPath)
                .as("keys that name one path name one module")
                .allSatisfy((path, modules) -> assertThat(modules).hasSize(1));
    }

    @Test
    void aModulesOwnPackagesUnderOtherKeysAreItsOwn() {
        final String credential = PREFIX + ".core.credential..";
        dependencies(credential, MODULES.get(credential), ownedBy(credential)).check(mainClasses());
    }

    @Test
    void anotherCoreModulesPackageIsStillRefused() {
        final String process = PREFIX + ".core.process..";
        assertThatThrownBy(
                        () ->
                                dependencies(process, MODULES.get(process), ownedBy(process))
                                        .check(
                                                new ClassFileImporter()
                                                        .importClasses(
                                                                org.fuin.porelo.core.process
                                                                        .PlantedRecordReach.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PREFIX + ".core.project.Project");
    }

    @Test
    void theHelperPomIsComparedWithoutImportingItsClasses() {
        assertThat(pomModules())
                .as("test helpers need a pom comparison despite their classpath exclusion")
                .contains(TEST_SUPPORT_POM);
        assertThat(MODULES)
                .as("test helpers remain outside the imported module package map")
                .doesNotContainKey(TEST_SUPPORT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo-core-process", "porelo-runtime", "porelo-shield"})
    void removingAHelperLibraryFromItsPomIsRefused(final String dependency) throws Exception {
        final Document pom = read(RepositoryFiles.root().resolve("apps/app-test-support/pom.xml"));
        final Element dependencies = children(pom.getDocumentElement(), "dependencies").getFirst();
        final Element removed =
                children(dependencies, "dependency").stream()
                        .filter(element -> text(element, "artifactId", "").equals(dependency))
                        .findFirst()
                        .orElseThrow();
        dependencies.removeChild(removed);

        assertThatThrownBy(
                        () ->
                                assertDependencies(
                                        TEST_SUPPORT_POM.path(),
                                        TEST_SUPPORT_POM.dependencies(),
                                        directDependencies(pom, TEST_SUPPORT_POM.path())))
                .as("the helper pom must retain the library packages its boundary admits")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(TEST_SUPPORT_POM.path())
                .hasMessageContaining(dependency);
    }

    @Test
    void removingAUsedDependencyFromTheMapNamesTheModuleAndDependency() throws Exception {
        final Module module = MODULES.get(CORE);
        final Set<Artifact> reduced = new HashSet<>(module.dependencies());
        reduced.remove(jar("porelo-contracts-base"));
        final Set<Artifact> declared =
                directDependencies(read(RepositoryFiles.root().resolve("core/pom.xml")), "core");
        assertThatThrownBy(() -> assertDependencies("core", reduced, declared))
                .as("core's use of the contracts' base must not outlive its map entry")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("core")
                .hasMessageContaining("porelo-contracts-base");

        final Module withoutBase =
                new Module(module.path(), module.artifact(), Set.copyOf(reduced));
        assertThatThrownBy(
                        () -> dependencies(CORE, withoutBase, ownedBy(CORE)).check(mainClasses()))
                .as("core's real bytecode still reaches the base after the map entry is removed")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("core")
                .hasMessageContaining(PREFIX + ".contracts.base.Json");
    }

    @Test
    void everyReactorModuleIsMappedOrExplicitlyExcluded() throws Exception {
        final Set<String> expected =
                MODULES.values().stream().map(Module::path).collect(Collectors.toSet());
        assertThat(expected)
                .as("a mapped module cannot also be excluded")
                .doesNotContainAnyElementsOf(EXCLUDED.keySet());
        expected.addAll(EXCLUDED.keySet());
        final Set<String> actual = new LinkedHashSet<>();
        reactorModules(RepositoryFiles.root(), Path.of(""), actual);
        assertThat(actual)
                .as("every module in every reactor profile has an explicit decision")
                .containsExactlyInAnyOrderElementsOf(expected);
        for (final var entry : EXCLUDED.entrySet()) {
            assertThat(entry.getValue()).as("reason for excluding %s", entry.getKey()).isNotBlank();
            if (!entry.getKey().equals("apps/app-test-support")) {
                final Path sources =
                        RepositoryFiles.root().resolve(entry.getKey()).resolve("src/main/java");
                if (Files.exists(sources)) {
                    try (var files = Files.walk(sources)) {
                        assertThat(files.filter(file -> file.toString().endsWith(".java")))
                                .as("excluded module %s has no main Java classes", entry.getKey())
                                .isEmpty();
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<scope>provided</scope>",
                "<optional>true</optional>",
                "<type>test-jar</type>",
                "<classifier>tests</classifier>"
            })
    void hiddenOrNonTestFixtureDependenciesAreRefused(final String attributes) {
        assertThatThrownBy(
                        () ->
                                directDependencies(
                                        pom(dependency("porelo-wire", attributes)), "fixture"))
                .as("Porelo dependencies must be required jars, with test jars confined to tests")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("fixture")
                .hasMessageContaining("porelo-wire");
    }

    @Test
    void jarAndTestJarWithTheSameArtifactIdAreComparedSeparately() throws Exception {
        final Document pom =
                pom(
                        dependency(
                                        "porelo-runtime",
                                        "<scope>runtime</scope><optional>false</optional>")
                                + dependency(
                                        "porelo-runtime",
                                        "<scope>test</scope><type>test-jar</type>")
                                + dependency("porelo-testing", "<scope>test</scope>")
                                + dependency("porelo-bom", "<type>pom</type>"));
        assertThat(directDependencies(pom, "fixture"))
                .as("runtime jars are included and test fixtures never replace them")
                .containsExactly(jar("porelo-runtime"));
    }

    @Test
    void aTestsClassifierJarIsSkippedInTestScope() throws Exception {
        assertThat(
                        directDependencies(
                                pom(
                                        dependency(
                                                "porelo-runtime",
                                                "<scope>test</scope><classifier>tests</classifier>")),
                                "fixture"))
                .as("a jar with the tests classifier is a fixture, never a main dependency")
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "${project.groupId}",
                "${porelo.groupId}",
                "${porelo.group.alias}",
                "org.fuin.${porelo.group.suffix}"
            })
    void propertyBasedPoreloGroupsAreCompared(final String group) throws Exception {
        final Document pom =
                parse(
                        "<project><groupId>org.fuin.porelo</groupId><properties>"
                                + "<porelo.groupId>org.fuin.porelo</porelo.groupId>"
                                + "<porelo.group.alias>${porelo.groupId}</porelo.group.alias>"
                                + "<porelo.group.suffix>porelo</porelo.group.suffix>"
                                + "</properties><dependencies>"
                                + dependency("porelo-wire", "")
                                        .replace(
                                                "<groupId>org.fuin.porelo</groupId>",
                                                "<groupId>" + group + "</groupId>")
                                + "</dependencies></project>");
        assertThat(directDependencies(pom, "fixture"))
                .as("property spelling cannot hide a direct Porelo dependency")
                .containsExactly(jar("porelo-wire"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"${project.groupId}", "${porelo.groupId}"})
    void localParentPropertiesAndTheProjectGroupAreInherited(
            final String group, @TempDir final Path directory) throws Exception {
        Files.writeString(
                directory.resolve("pom.xml"),
                "<project><groupId>org.fuin.porelo</groupId><artifactId>fixture-parent</artifactId>"
                        + "<properties><porelo.group.suffix>overridden</porelo.group.suffix>"
                        + "<porelo.groupId>org.fuin.${porelo.group.suffix}</porelo.groupId></properties></project>");
        final Path module = Files.createDirectory(directory.resolve("module"));
        final Path pom = module.resolve("pom.xml");
        Files.writeString(
                pom,
                "<project><parent><groupId>org.fuin.porelo</groupId>"
                        + "<artifactId>fixture-parent</artifactId></parent>"
                        + "<properties><porelo.group.suffix>porelo</porelo.group.suffix></properties>"
                        + "<dependencies>"
                        + dependency("porelo-wire", "")
                                .replace(
                                        "<groupId>org.fuin.porelo</groupId>",
                                        "<groupId>" + group + "</groupId>")
                        + "</dependencies></project>");

        assertThat(directDependencies(read(pom), "fixture"))
                .as(
                        "local parent properties inherit with child overrides, without resolving"
                                + " dependencies")
                .containsExactly(jar("porelo-wire"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"${unknown.groupId}", "${porelo.missing.groupId}"})
    void unresolvedGroupsOfPoreloArtifactsAreRefused(final String group) {
        assertThatThrownBy(
                        () ->
                                directDependencies(
                                        pom(
                                                dependency("porelo-wire", "")
                                                        .replace(
                                                                "<groupId>org.fuin.porelo</groupId>",
                                                                "<groupId>"
                                                                        + group
                                                                        + "</groupId>")),
                                        "fixture"))
                .as("an unresolved group must not silently hide a Porelo-looking artifact")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("fixture")
                .hasMessageContaining("porelo-wire")
                .hasMessageContaining(group);
    }

    @Test
    void cyclicGroupPropertiesAreRefused() {
        assertThatThrownBy(
                        () ->
                                directDependencies(
                                        parse(
                                                "<project><properties><porelo.first>${porelo.second}</porelo.first>"
                                                        + "<porelo.second>${porelo.first}</porelo.second></properties><dependencies>"
                                                        + dependency("porelo-wire", "")
                                                                .replace(
                                                                        "<groupId>org.fuin.porelo</groupId>",
                                                                        "<groupId>${porelo.first}</groupId>")
                                                        + "</dependencies></project>"),
                                        "fixture"))
                .as("group property expansion must terminate and name a cycle")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo.first");
    }

    @Test
    void dependencyManagementAndProfileDependenciesAreNotDirectBaseDependencies() throws Exception {
        final Document pom =
                parse(
                        "<project><dependencyManagement><dependencies>"
                                + dependency("porelo-wire", "")
                                + "</dependencies></dependencyManagement><profiles><profile><dependencies>"
                                + dependency("porelo-core", "")
                                + "</dependencies></profile></profiles></project>");
        assertThat(directDependencies(pom, "fixture"))
                .as("only direct dependencies of this module are compared")
                .isEmpty();
    }

    @Test
    void aPomWithADoctypeIsRefused() {
        assertThatThrownBy(() -> parse("<!DOCTYPE project [<!ENTITY name 'wire'>]><project/>"))
                .as("reading a pom must never resolve a document type or external entity")
                .isInstanceOf(SAXException.class);
    }

    private static void assertDependencies(
            final String path, final Set<Artifact> mapped, final Set<Artifact> declared) {
        assertThat(mapped)
                .as("direct Porelo dependencies of %s match its package map", path)
                .containsExactlyInAnyOrderElementsOf(declared);
    }

    private static Collection<Module> pomModules() {
        final Set<Module> modules = new LinkedHashSet<>(MODULES.values());
        modules.add(TEST_SUPPORT_POM);
        return List.copyOf(modules);
    }

    private static Set<Artifact> directDependencies(final Document pom, final String path) {
        final Set<Artifact> result = new LinkedHashSet<>();
        final Map<String, String> properties = properties(pom);
        for (final Element dependencies : children(pom.getDocumentElement(), "dependencies")) {
            for (final Element dependency : children(dependencies, "dependency")) {
                final String id = text(dependency, "artifactId", "");
                final String group =
                        resolve(text(dependency, "groupId", ""), properties, new HashSet<>(), path);
                if (id.startsWith("porelo-") || id.equals("porelod")) {
                    assertThat(group)
                            .as("%s: unresolved groupId %s for %s", path, group, id)
                            .doesNotContain("${");
                }
                if (!group.equals(PREFIX)) {
                    continue;
                }
                final String type = text(dependency, "type", "jar");
                final Artifact artifact =
                        new Artifact(
                                id,
                                type.equals("jar")
                                                && text(dependency, "classifier", "")
                                                        .equals("tests")
                                        ? "test-jar"
                                        : type);
                final String scope = text(dependency, "scope", "compile");
                assertThat(scope)
                        .as("%s: %s must not be provided", path, artifact)
                        .isNotEqualTo("provided");
                assertThat(text(dependency, "optional", "false"))
                        .as("%s: %s must not be optional", path, artifact)
                        .isEqualTo("false");
                if (artifact.type().equals("test-jar")) {
                    assertThat(scope)
                            .as("%s: %s is only allowed in test scope", path, artifact)
                            .isEqualTo("test");
                } else if (artifact.type().equals("jar") && !scope.equals("test")) {
                    assertThat(scope)
                            .as("%s: %s must have compile or runtime scope", path, artifact)
                            .isIn("compile", "runtime");
                    result.add(artifact);
                }
            }
        }
        return Set.copyOf(result);
    }

    /**
     * Built-in group aliases are resolved alongside raw properties, after local parent inheritance.
     */
    private static Map<String, String> properties(final Document pom) {
        final Element project = pom.getDocumentElement();
        final Map<String, String> result = new LinkedHashMap<>();
        for (final Element block : children(project, "properties")) {
            for (final Element property : children(block, "*")) {
                result.put(property.getTagName(), property.getTextContent().trim());
            }
        }
        final String parentGroup =
                children(project, "parent").stream()
                        .findFirst()
                        .map(parent -> text(parent, "groupId", ""))
                        .orElse("");
        final String group = text(project, "groupId", parentGroup);
        result.put("project.groupId", group);
        result.put("pom.groupId", group);
        return result;
    }

    private static String resolve(
            final String value,
            final Map<String, String> properties,
            final Set<String> expanding,
            final String path) {
        final Matcher matcher = PROPERTY.matcher(value);
        final StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            final String name = matcher.group(1);
            if (!properties.containsKey(name)) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            assertThat(expanding.add(name)).as("%s: cyclic pom property %s", path, name).isTrue();
            final String replacement = resolve(properties.get(name), properties, expanding, path);
            expanding.remove(name);
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        return matcher.appendTail(result).toString();
    }

    private static void reactorModules(
            final Path root, final Path relative, final Set<String> result) throws Exception {
        final String path = relative.toString().isEmpty() ? "." : relative.toString();
        assertThat(result.add(path)).as("reactor module %s is listed once", path).isTrue();
        final Document pom = read(root.resolve(relative).resolve("pom.xml"));
        final var modules = pom.getElementsByTagName("module");
        for (int i = 0; i < modules.getLength(); i++) {
            reactorModules(
                    root,
                    relative.resolve(modules.item(i).getTextContent().trim()).normalize(),
                    result);
        }
    }

    private static Document read(final Path path) throws Exception {
        return read(path, new HashSet<>());
    }

    /** Only local relative parents contribute properties; external parents are never fetched. */
    private static Document read(final Path path, final Set<Path> ancestors) throws Exception {
        final Path file = path.toAbsolutePath().normalize();
        assertThat(ancestors.add(file)).as("local pom parent cycle at %s", file).isTrue();
        final Document pom = parse(Files.readString(file));
        final Element project = pom.getDocumentElement();
        for (final Element parent : children(project, "parent")) {
            final String relative = text(parent, "relativePath", "../pom.xml");
            if (relative.isEmpty()) {
                continue;
            }
            Path parentFile = file.getParent().resolve(relative).normalize();
            if (Files.isDirectory(parentFile)) {
                parentFile = parentFile.resolve("pom.xml");
            }
            assertThat(parentFile).as("local parent of %s", file).isRegularFile();
            final Document inherited = read(parentFile, ancestors);
            final Map<String, String> own = properties(pom);
            final Element destination =
                    children(project, "properties").stream()
                            .findFirst()
                            .orElseGet(
                                    () -> {
                                        final Element created = pom.createElement("properties");
                                        project.appendChild(created);
                                        return created;
                                    });
            for (final Element block : children(inherited.getDocumentElement(), "properties")) {
                for (final Element property : children(block, "*")) {
                    if (!own.containsKey(property.getTagName())) {
                        destination.appendChild(pom.importNode(property, true));
                    }
                }
            }
        }
        ancestors.remove(file);
        return pom;
    }

    private static Document parse(final String xml) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        final DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    private static Document pom(final String dependencies) throws Exception {
        return parse("<project><dependencies>" + dependencies + "</dependencies></project>");
    }

    private static String dependency(final String artifact, final String attributes) {
        return "<dependency><groupId>org.fuin.porelo</groupId><artifactId>"
                + artifact
                + "</artifactId>"
                + attributes
                + "</dependency>";
    }

    private static List<Element> children(final Element parent, final String name) {
        final List<Element> result = new ArrayList<>();
        final var children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element element
                    && (name.equals("*") || element.getTagName().equals(name))) {
                result.add(element);
            }
        }
        return result;
    }

    private static String text(final Element parent, final String name, final String fallback) {
        return children(parent, name).stream()
                .findFirst()
                .map(Element::getTextContent)
                .map(String::trim)
                .orElse(fallback);
    }

    @Test
    void everyClassOfASharedPackageLiesInTheModuleThatOwnsIt() {
        final List<JavaClass> shared =
                mainClasses().stream()
                        .filter(
                                type ->
                                        SPLIT.keySet().stream()
                                                .map(ModuleRelationsTest::splitPackage)
                                                .anyMatch(
                                                        pkg ->
                                                                matches(
                                                                        pkg + "..",
                                                                        type.getPackageName())))
                        .filter(type -> !type.getSimpleName().equals("package-info"))
                        .toList();
        assertThat(shared).as("classes of the shared package are imported").isNotEmpty();
        assertThat(shared)
                .allSatisfy(
                        type ->
                                assertThat(liesIn(type, MODULES.get(owner(type).orElseThrow())))
                                        .as("%s lies in the module its key names", type.getName())
                                        .isTrue());
    }

    @Test
    void aClassFromAJarOrAClassesFolderOfTheModuleLiesInIt() {
        final Path target = RepositoryFiles.root().resolve("wire").resolve("target");
        final String jar = target.resolve("porelo-wire.jar").toFile().toURI().toString();
        final Module wire = MODULES.get(WIRE);
        assertThat(
                        liesIn(
                                URI.create(
                                        "jar:" + jar + "!/org/fuin/porelo/wire/LimitFactors.class"),
                                wire))
                .as("a class in wire's reactor jar, as a class loader names it")
                .isTrue();
        assertThat(
                        liesIn(
                                target.resolve("classes/org/fuin/porelo/wire/LimitFactors.class")
                                        .toUri(),
                                wire))
                .as("a class in wire's classes folder")
                .isTrue();
        assertThat(
                        liesIn(
                                RepositoryFiles.root()
                                        .resolve("wire-adapter/target/classes/LimitFactors.class")
                                        .toUri(),
                                wire))
                .as("a class of a module whose folder starts like wire's")
                .isFalse();
    }

    @Test
    void aClassInAnotherModulesJarIsSeen() {
        final JavaClasses imported = mainClasses();
        assertThat(liesIn(imported.get(WIRE + ".LimitFactors"), MODULES.get(TASK_RECORDS)))
                .as("wire's LimitFactors in task-records")
                .isFalse();
        assertThat(liesIn(imported.get(WIRE + ".TaskProfile"), MODULES.get(WIRE)))
                .as("TaskProfile in wire")
                .isFalse();
        assertThat(liesIn(imported.get(WIRE + ".TaskProfile"), MODULES.get(TASK_RECORDS)))
                .as("TaskProfile in task-records")
                .isTrue();
        assertThat(liesIn(imported.get(WIRE + ".SocketContext"), MODULES.get(WIRE)))
                .as("SocketContext in wire")
                .isTrue();
        assertThat(liesIn(imported.get(WIRE + ".BuildFields"), MODULES.get(WIRE_ADAPTER_ROOT)))
                .as("BuildFields in wire-adapter")
                .isTrue();
    }

    @Test
    void aModuleThatNamesWireAloneMayNotUseTheAdaptersRootClasses() {
        final String key = PREFIX + ".app.model..";
        final Module module = MODULES.get(key);
        final Set<Artifact> reduced = new HashSet<>(module.dependencies());
        assertThat(reduced.remove(jar("porelo-wire-adapter"))).isTrue();
        assertThat(reduced).contains(jar("porelo-wire"));
        assertThatThrownBy(
                        () ->
                                dependencies(
                                                key,
                                                new Module(
                                                        module.path(),
                                                        module.artifact(),
                                                        Set.copyOf(reduced)),
                                                ownedBy(key))
                                        .check(mainClasses()))
                .as("app-model uses BuildFields, which porelo-wire no longer holds")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(WIRE + ".BuildFields");
    }

    @Test
    void theExactWireKeyRefusesTheMovedPackages() {
        final JavaClasses imported = mainClasses();
        final DescribedPredicate<JavaClass> wireAlone = allowedTargets(Set.of(WIRE));
        assertThat(wireAlone.test(imported.get(WIRE + ".LimitFactors")))
                .as("LimitFactors with wire alone")
                .isTrue();
        assertThat(wireAlone.test(imported.get(WIRE + ".adapter.AdapterDescription")))
                .as("AdapterDescription with wire alone")
                .isFalse();
        assertThat(
                        allowedTargets(Set.of(WIRE, WIRE + ".adapter.."))
                                .test(imported.get(WIRE + ".adapter.AdapterDescription")))
                .as("AdapterDescription with wire-adapter")
                .isTrue();
    }

    @Test
    void theWireModulesNameOnlyEachOther() {
        assertThat(MODULES.get(WIRE).dependencies())
                .as("porelo-wire's")
                .containsExactly(jar("porelo-contracts-base"));
        assertThat(WIRE_ADAPTER_MODULE.dependencies())
                .as("porelo-wire-adapter's")
                .containsExactlyInAnyOrder(
                        jar("porelo-contracts-adapter"),
                        jar("porelo-contracts-base"),
                        jar("porelo-contracts-http"),
                        jar("porelo-wire"));
    }

    @Test
    void noClassOfASharedPackageIsListedUnderTwoKeys() {
        final Map<String, String> seen = new HashMap<>();
        SPLIT.forEach(
                (key, names) ->
                        names.forEach(
                                name ->
                                        assertThat(seen.put(splitPackage(key) + "." + name, key))
                                                .as("%s listed under %s and another key", name, key)
                                                .isNull()));
    }

    /** Names a nested class and an array of a shared package's classes, as a user would. */
    @SuppressWarnings("unused")
    private static final class SharedTypesUser {
        private org.fuin.porelo.wire.@org.jspecify.annotations.Nullable TaskProfile[] profiles;
        private org.fuin.porelo.wire.RootOwnedFile.@org.jspecify.annotations.Nullable Attributes
                attributes;
    }

    @Test
    void aNestedClassAndAnArrayOfASharedPackageBelongToTheirModule() {
        final JavaClass user = new ClassFileImporter().importClass(SharedTypesUser.class);
        final JavaClass array = user.getField("profiles").getRawType();
        final JavaClass nested = user.getField("attributes").getRawType();
        assertThat(owner(array)).as("owner of %s", array.getName()).contains(TASK_RECORDS);
        assertThat(owner(nested)).as("owner of %s", nested.getName()).contains(HOST_FILES);
        final DescribedPredicate<JavaClass> wireAlone = allowedTargets(Set.of(WIRE));
        assertThat(wireAlone.test(array)).as("an array of TaskProfile with wire alone").isFalse();
        assertThat(wireAlone.test(nested)).as("RootOwnedFile.Attributes with wire alone").isFalse();
        assertThat(allowedTargets(Set.of(WIRE, HOST_FILES)).test(nested))
                .as("RootOwnedFile.Attributes with host-files")
                .isTrue();
    }

    @Test
    void everyListedClassOfASharedPackageExists() {
        final JavaClasses imported = mainClasses();
        SPLIT.forEach(
                (key, names) ->
                        assertThat(names)
                                .as("classes listed for %s", key)
                                .allSatisfy(
                                        name ->
                                                assertThat(
                                                                imported.contain(
                                                                        splitPackage(key)
                                                                                + "."
                                                                                + name))
                                                        .as(name)
                                                        .isTrue()));
    }

    @Test
    void aClassOfASharedPackageNeedsItsOwnModuleNotThePackagesModule() {
        final String key = PREFIX + ".app.taskstate..";
        final Module module = MODULES.get(key);
        final Set<Artifact> reduced = new HashSet<>(module.dependencies());
        assertThat(reduced.remove(jar("porelo-task-records"))).isTrue();
        assertThat(reduced).contains(jar("porelo-wire"));
        assertThatThrownBy(
                        () ->
                                dependencies(
                                                key,
                                                new Module(
                                                        module.path(),
                                                        module.artifact(),
                                                        Set.copyOf(reduced)),
                                                ownedBy(key))
                                        .check(mainClasses()))
                .as("ReviewText uses TaskProfile, which porelo-wire no longer holds")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PREFIX + ".wire.TaskProfile");
    }

    /**
     * In the reactor a class lies under this checkout's <path>/target/, from a local repository
     * under /org/fuin/porelo/<artifact>/<version>/.
     */
    private static boolean liesIn(final JavaClass type, final Module module) {
        return type.getSource().map(source -> liesIn(source.getUri(), module)).orElse(false);
    }

    /**
     * Whether a class read from {@code uri} comes from {@code module}: from its {@code target}
     * folder (its classes or, in a whole reactor, its jar), or from its artifact in a Maven
     * repository. The paths are compared, not the texts: a jar's URI says {@code jar:file:/...}, a
     * folder's {@code file:///...}.
     */
    private static boolean liesIn(final URI uri, final Module module) {
        final String text = uri.toString();
        if (text.contains("/org/fuin/porelo/" + module.artifact() + "/")) {
            return true;
        }
        final String file =
                text.startsWith("jar:")
                        ? text.substring(
                                "jar:".length(),
                                text.contains("!/") ? text.indexOf("!/") : text.length())
                        : text;
        if (!file.startsWith("file:")) {
            return false;
        }
        return Path.of(URI.create(file))
                .normalize()
                .startsWith(
                        RepositoryFiles.root()
                                .resolve(module.path())
                                .resolve("target")
                                .normalize());
    }

    private static ArchRule dependencies(
            final String key, final Module module, final DescribedPredicate<JavaClass> origins) {
        final Set<String> allowed = new HashSet<>();
        allowed.add(key);
        // A module's own packages are all its own, however many keys it is mapped under.
        MODULES.forEach(
                (other, owner) -> {
                    if (owner.artifact().equals(module.artifact())) {
                        allowed.add(other);
                    }
                });
        for (final Artifact dependency : module.dependencies()) {
            final List<String> packages =
                    MODULES.entrySet().stream()
                            .filter(entry -> entry.getValue().artifact().equals(dependency.id()))
                            .map(Map.Entry::getKey)
                            .toList();
            if (packages.isEmpty()) {
                assertThat(EXTERNAL)
                        .as("package declaration for %s used by %s", dependency, module.path())
                        .containsKey(dependency.id());
                allowed.add(EXTERNAL.get(dependency.id()));
            } else {
                allowed.addAll(packages);
            }
        }
        return classes()
                .that(origins)
                .should()
                .onlyDependOnClassesThat(allowedTargets(allowed))
                .because(module.path() + " declares every Porelo module its main code uses");
    }

    private static DescribedPredicate<JavaClass> ownedBy(final String key) {
        return DescribedPredicate.describe(
                "belong to " + key, type -> owner(type).filter(key::equals).isPresent());
    }

    /** The key of the module that holds a class: a shared package's listed class by its own key. */
    private static Optional<String> owner(final JavaClass type) {
        final JavaClass base = type.getBaseComponentType();
        final String topLevel = base.getName().split("\\$", 2)[0];
        for (final Map.Entry<String, Set<String>> split : SPLIT.entrySet()) {
            final String shared = splitPackage(split.getKey());
            if (base.getPackageName().equals(shared)
                    && split.getValue().contains(topLevel.substring(shared.length() + 1))) {
                return Optional.of(split.getKey());
            }
        }
        return owner(base.getPackageName());
    }

    private static String splitPackage(final String key) {
        return key.substring(0, key.indexOf('#'));
    }

    private static DescribedPredicate<JavaClass> allowedTargets(final Set<String> allowed) {
        return DescribedPredicate.describe(
                "reside outside " + PREFIX + " or belong to " + new TreeSet<>(allowed),
                type -> {
                    final String pkg = type.getBaseComponentType().getPackageName();
                    if (!matches(PREFIX + "..", pkg)) {
                        return true;
                    }
                    return owner(type)
                            .map(allowed::contains)
                            .orElseGet(() -> allowed.stream().anyMatch(p -> matches(p, pkg)));
                });
    }

    private static Optional<String> owner(final String packageName) {
        return MODULES.keySet().stream()
                .filter(key -> matches(key, packageName))
                .max(Comparator.comparingInt(String::length));
    }

    private static boolean matches(final String pattern, final String packageName) {
        final String base = basePackage(pattern);
        return packageName.equals(base)
                || (pattern.endsWith("..") && packageName.startsWith(base + "."));
    }

    private static String basePackage(final String pattern) {
        return pattern.endsWith("..") ? pattern.substring(0, pattern.length() - 2) : pattern;
    }

    private static void assertCovered(final JavaClasses imported) {
        assertThat(imported.stream().filter(type -> !exempt(type.getPackageName())))
                .as("every imported main class belongs to a mapped module")
                .allSatisfy(
                        type ->
                                assertThat(owner(type))
                                        .as("module owning %s", type.getName())
                                        .isPresent());
    }

    private static boolean exempt(final String packageName) {
        return matches(TEST_SUPPORT, packageName)
                || EXTERNAL.values().stream().anyMatch(pattern -> matches(pattern, packageName));
    }

    private static void assertImports(final JavaClasses imported) {
        MODULES.forEach(
                (key, module) -> {
                    if (active(module)) {
                        assertImport(key, module, imported);
                    }
                });
    }

    private static void assertImport(
            final String key, final Module module, final JavaClasses imported) {
        assertThat(imported.stream().filter(ownedBy(key)))
                .as("main classes of %s (%s) are on the class path", module.path(), key)
                .isNotEmpty();
    }

    private static boolean active(final Module module) {
        return !TOOLS.contains(module.path())
                || ModuleRelationsTest.class.getResource("/porelo-architecture-tools") != null;
    }

    private static JavaClasses mainClasses() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(PREFIX);
    }

    private static JavaClasses withPlanted() {
        final String file = PlantedModuleUse.class.getName().replace('.', '/') + ".class";
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || location.contains(file))
                .importPackages(PREFIX);
    }

    /** Each module's direct dependencies by artifact, as {@code MODULES} holds them to the poms. */
    static Map<String, Set<String>> directDependencies() {
        final Map<String, Set<String>> direct = new HashMap<>();
        for (final Module module : MODULES.values()) {
            direct.put(
                    module.artifact(),
                    module.dependencies().stream().map(Artifact::id).collect(Collectors.toSet()));
        }
        return direct;
    }

    private static Artifact jar(final String id) {
        return new Artifact(id, "jar");
    }

    private static Module module(
            final String path, final String artifact, final String... dependencies) {
        return new Module(
                path,
                artifact,
                Set.of(dependencies).stream()
                        .map(ModuleRelationsTest::jar)
                        .collect(Collectors.toSet()));
    }

    private record Module(String path, String artifact, Set<Artifact> dependencies) {}

    private record Artifact(String id, String type) {}
}
