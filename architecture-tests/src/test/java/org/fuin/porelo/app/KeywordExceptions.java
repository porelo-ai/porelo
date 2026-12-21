package org.fuin.porelo.app;

import java.util.List;
import java.util.Set;

/**
 * What {@link KeywordFreeTest} tolerates besides the host forge part: outside products that Porelo
 * still describes or mirrors, and words used in another sense. Each entry names a file, the words
 * tolerated there and why; an entry that matches nothing fails the test, so a list only shrinks.
 * The outside products leave Porelo later, each entry with the file that goes.
 */
final class KeywordExceptions {

    private KeywordExceptions() {}

    static final String OUTSIDE = "outside products Porelo still describes, leaving later";

    static final String OTHER_SENSE = "a word used in another sense";

    private static KeywordFreeTest.Tolerated outside(
            final String path, final String reason, final String... words) {
        return new KeywordFreeTest.Tolerated(OUTSIDE, path, Set.of(words), reason);
    }

    private static KeywordFreeTest.Tolerated sense(
            final String path, final String reason, final String... words) {
        return new KeywordFreeTest.Tolerated(OTHER_SENSE, path, Set.of(words), reason);
    }

    /** Files that describe or mirror an outside product, with the words tolerated there. */
    static final List<KeywordFreeTest.Tolerated> OUTSIDE_PRODUCTS =
            List.of(
                    outside(
                            "daemon/src/test/java/org/fuin/porelo/daemon/PoreloDaemonTest.java",
                            "the provider definition with the real dialect and its answers, which leaves with the stub's dialect",
                            "anthropic"),
                    outside(
                            "apps/app/src/test/java/org/fuin/porelo/app/task/StartExistingReasonTest.java",
                            "a stub-agent provider file feeding the real dialect, which leaves with the stub's dialect",
                            "anthropic"),
                    outside(
                            "apps/app/src/test/java/org/fuin/porelo/app/task/StartExistingPinTest.java",
                            "a stub-agent provider file feeding the real dialect, which leaves with the stub's dialect",
                            "anthropic"),
                    outside(
                            "doc/credentials.md",
                            "page text describing the credentials of outside providers and forges",
                            "github"),
                    outside(
                            "doc/messages-details.md",
                            "page text describing an outside transport and its names",
                            "matrix"),
                    outside(
                            "doc/messages.md",
                            "page text describing an outside transport and its names",
                            "matrix"),
                    outside(
                            "doc/credentials-details.md",
                            "page text describing an outside transport and its names",
                            "anthropic",
                            "codex",
                            "github",
                            "gemini",
                            "forgejo"),
                    outside(
                            "doc/commands-details.md",
                            "page text describing an outside transport and its names",
                            "claude",
                            "gemini",
                            "forgejo",
                            "github"),
                    outside(
                            "doc/build-details.md",
                            "page text describing an outside message filter and its package",
                            "sluice"),
                    outside(
                            "acceptance/kit/src/test/java/org/fuin/porelo/acceptance/MessageFilterTest.java",
                            "the package and tool names of an outside message filter",
                            "sluice"),
                    outside(
                            "acceptance/kit/src/main/resources/org/fuin/porelo/acceptance/message-filter.properties",
                            "the package and tool names of an outside message filter",
                            "sluice"),
                    outside(
                            "acceptance/kit/src/main/java/org/fuin/porelo/acceptance/MessageFilter.java",
                            "the package and tool names of an outside message filter",
                            "sluice"),
                    outside(
                            "acceptance/kit/README.md",
                            "the package and tool names of an outside message filter",
                            "sluice"),
                    outside(
                            "doc/getting-started.md",
                            "the install name of an outside interface package",
                            "frontend"),
                    outside(
                            "doc/project-file.md",
                            "page text naming the hosts of the git-hosting set",
                            "bitbucket",
                            "github",
                            "gitlab"),
                    outside(
                            "doc/running-details.md",
                            "the real adapter package names and their install path",
                            "github"),
                    outside(
                            "doc/build-readers.md",
                            "page describing how each real forge reports jobs",
                            "bitbucket",
                            "github",
                            "gitlab"),
                    outside(
                            "gate/src/test/java/org/fuin/porelo/gate/ReviewRankingTest.java",
                            "the test lists real products' CI definition names to show Porelo holds none of its own",
                            "bitbucket",
                            "github",
                            "gitlab"),
                    outside(
                            "architecture-tests/src/test/java/org/fuin/porelo/app/ForgeUrlScanTest.java",
                            "the scan looks for a real forge API literal that a shipped file holds; renaming it would blind the scan",
                            "github",
                            "claude"),
                    outside(
                            "acceptance/suite/src/test/resources/org/fuin/porelo/acceptance/gate/gate-review.feature",
                            "the CI definition path the gate ranks dangerous, from the forge adapter's own list",
                            "github"),
                    outside(
                            "acceptance/legs/src/test/java/org/fuin/porelo/legs/LegTest.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "acceptance/legs/src/main/java/org/fuin/porelo/legs/Leg.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "architecture-tests/src/test/java/org/fuin/porelo/app/AgentIsolationTest.java",
                            "the isolation test names the agents and providers it scans for, so the names themselves must be written",
                            "anthropic",
                            "claude",
                            "gemini",
                            "github"),
                    outside(
                            "apps/app/src/test/java/org/fuin/porelo/app/StartCredentialEffectsTest.java",
                            "the provider fixture the stub agent is driven through, whose dialect is still the real one; leaves with the stub's dialect",
                            "anthropic"),
                    outside(
                            "acceptance/kit/src/main/resources/org/fuin/porelo/acceptance/task-upgrade.py",
                            "the provider file written for the stub agent, whose request shape and key variable are still the real provider's; leaves when the stub speaks a neutral dialect",
                            "anthropic"),
                    outside(
                            "doc/decisions.md",
                            "the decision record, which names the real products, agents and forges its decisions are about, and the removed Issues and Planning contracts in its contract history; its omp lines are OMP_NUM_THREADS",
                            "board",
                            "issue",
                            "issues",
                            "story",
                            "claude",
                            "codex",
                            "omp",
                            "forgejo",
                            "github",
                            "frontend",
                            "matrix",
                            "planner",
                            "sluice"),
                    outside(
                            ".gitignore",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github",
                            "claude"),
                    outside(
                            "CONTRIBUTING.md",
                            "main code's own literal that names a forge host, adapter or data it works with",
                            "github"),
                    outside(
                            "README.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "github",
                            "anthropic",
                            "claude",
                            "codex",
                            "frontend"),
                    outside(
                            "SECURITY.md",
                            "main code's own literal that names a forge host, adapter or data it works with",
                            "github"),
                    outside(
                            "acceptance/legs/README.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "github"),
                    outside(
                            "acceptance/legs/src/main/java/org/fuin/porelo/legs/Main.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github",
                            "matrix"),
                    outside(
                            "acceptance/legs/src/test/java/org/fuin/porelo/legs/LegBuildStubTest.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "acceptance/legs/src/test/java/org/fuin/porelo/legs/LegTimeLimitTest.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/PullRequestPins.java",
                            "main code's own literal that names a forge host, adapter or data it works with",
                            "forgejo",
                            "github",
                            "gitlab"),
                    outside(
                            "apps/app/src/test/java/org/fuin/porelo/app/taskstate/ReviewTextTest.java",
                            "a test that mirrors the forge literal of main code, which still names that forge",
                            "github"),
                    outside(
                            "apps/app/src/test/resources/forge-answers/forgejo-create-repository.json",
                            "a recorded real answer of an outside forge",
                            "forgejo",
                            "issue",
                            "issues",
                            "tracker"),
                    outside(
                            "apps/app/src/test/resources/forge-answers/github-card-pull.json",
                            "a recorded real answer of an outside forge",
                            "github",
                            "issue",
                            "issues",
                            "milestone"),
                    outside(
                            "apps/app/src/test/resources/forge-answers/github-create-repository.json",
                            "a recorded real answer of an outside forge",
                            "github",
                            "issue",
                            "issues"),
                    outside(
                            "architecture-tests/src/test/resources/contract-baselines/Admin.varlink",
                            "the baseline copy of a contract file, whose comment names the forges it was written against",
                            "forgejo",
                            "github"),
                    outside(
                            "architecture-tests/src/test/resources/contract-baselines/Build.varlink",
                            "the baseline copy of a contract file, whose comment names the forges it was written against",
                            "bitbucket",
                            "github",
                            "gitlab"),
                    outside(
                            "architecture-tests/src/test/resources/contract-baselines/Directory.varlink",
                            "the baseline copy of a contract file, whose comment names the forges it was written against",
                            "forgejo",
                            "github"),
                    outside(
                            "architecture-tests/src/test/resources/contract-baselines/Review.varlink",
                            "the baseline copy of a contract file, whose comment names the forges it was written against",
                            "forgejo",
                            "github"),
                    outside(
                            "builds/api/src/main/resources/org/fuin/porelo/build/api/org.fuin.porelo.Admin1.varlink",
                            "a contract comment that names the forges it was written against",
                            "forgejo",
                            "github"),
                    outside(
                            "builds/api/src/main/resources/org/fuin/porelo/build/api/org.fuin.porelo.Build3.varlink",
                            "a contract comment that names the forges it was written against",
                            "bitbucket",
                            "github",
                            "gitlab"),
                    outside(
                            "builds/api/src/main/resources/org/fuin/porelo/build/api/org.fuin.porelo.Directory1.varlink",
                            "a contract comment that names the forges it was written against",
                            "forgejo",
                            "github"),
                    outside(
                            "builds/api/src/main/resources/org/fuin/porelo/build/api/org.fuin.porelo.Review2.varlink",
                            "a contract comment that names the forges it was written against",
                            "forgejo",
                            "github"),
                    outside(
                            "changelog/logchange-config.yml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "changelog/unreleased/forgejo-repository-not-there.yml",
                            "an unreleased entry that describes a fix at an outside forge",
                            "forgejo"),
                    outside(
                            "changelog/unreleased/git-credential-host-parsed.yml",
                            "an unreleased entry that describes a fix at an outside forge",
                            "github"),
                    outside(
                            "changelog/unreleased/github-app-revoke-list.yml",
                            "an unreleased entry that describes a fix at an outside forge",
                            "github"),
                    outside(
                            "changelog/unreleased/porelo-host-project-verbs.yml",
                            "an unreleased entry that describes a fix at an outside forge",
                            "forgejo"),
                    outside(
                            "ci-check/README.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "github"),
                    outside(
                            "ci-check/pom.xml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "ci-check/src/test/java/org/fuin/porelo/ci/PublishTokenTest.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "clearance/pom.xml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "dist/package-check/src/main/java/org/fuin/porelo/packagecheck/Images.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "dist/package-check/src/main/java/org/fuin/porelo/packagecheck/Main.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "dist/package-check/src/main/java/org/fuin/porelo/packagecheck/Mirrors.java",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "doc/agents.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "github",
                            "anthropic",
                            "claude",
                            "codex",
                            "gemini",
                            "omp"),
                    outside(
                            "doc/configuration-details.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "github"),
                    outside(
                            "doc/review-profile.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "github"),
                    outside(
                            "doc/way-of-working.md",
                            "page text describing an outside forge or provider, or an example that names its host",
                            "forgejo"),
                    outside(
                            "downloads.yml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "egress/git-hosting.yaml",
                            "main code's own literal that names a forge host, adapter or data it works with",
                            "bitbucket",
                            "github",
                            "gitlab"),
                    outside(
                            "gate/src/test/java/org/fuin/porelo/gate/review/CommentFieldsTest.java",
                            "a test that mirrors the forge literal of main code, which still names that forge",
                            "github"),
                    outside(
                            "organization/git-tree/src/main/java/org/fuin/porelo/organization/gittree/GitTreeStore.java",
                            "main code's own literal that names a forge host, adapter or data it works with",
                            "github"),
                    outside(
                            "pom.xml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "porelo.yml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github",
                            "frontend"),
                    outside(
                            "runtime/pom.xml",
                            "CI and build environment: GitHub Actions' own variable names and the project's metadata",
                            "github"),
                    outside(
                            "runtime/src/test/java/org/fuin/porelo/runtime/MirrorListsTest.java",
                            "a test that mirrors the forge literal of main code, which still names that forge",
                            "github"),
                    outside(
                            "task-records/src/main/java/org/fuin/porelo/wire/CredentialShapes.java",
                            "main code's own literal that names a forge host, adapter or data it works with",
                            "github"));

    /** Files that use a word of the list in another sense. */
    static final List<KeywordFreeTest.Tolerated> OTHER =
            List.of(
                    sense(
                            "architecture-tests/src/test/java/org/fuin/porelo/app/JavaCompatibilityPomsTest.java",
                            "the japicmp plugin's Maven group id, com.github.siom79.japicmp",
                            "github"),
                    sense(
                            "builds/api/pom.xml",
                            "the japicmp plugin's Maven group id, com.github.siom79.japicmp",
                            "github"),
                    sense(
                            "ecosystems/api/pom.xml",
                            "the japicmp plugin's Maven group id, com.github.siom79.japicmp",
                            "github"),
                    sense(
                            "wire-adapter/pom.xml",
                            "the japicmp plugin's Maven group id, com.github.siom79.japicmp",
                            "github"),
                    sense(
                            "wire-varlink/pom.xml",
                            "the japicmp plugin's Maven group id, com.github.siom79.japicmp",
                            "github"),
                    sense(
                            "wire/pom.xml",
                            "the japicmp plugin's Maven group id, com.github.siom79.japicmp",
                            "github"),
                    sense(
                            "daemon/src/test/java/org/fuin/porelo/daemon/VerifySignatureMethodTest.java",
                            "the old fixed signature namespace, named to prove it is refused",
                            "planner"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunHelpTest.java",
                            "a guard that the help text no longer names the removed work words",
                            "issue",
                            "issues"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/vault/IdentityKeePassXcTest.java",
                            "a guard that the shown text names no real forge",
                            "github"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/IdentityCreateCommandTest.java",
                            "a guard that the shown text names no real forge",
                            "github"),
                    sense(
                            "runtime/src/test/java/org/fuin/porelo/runtime/ImageSettingsTest.java",
                            "DEBIAN_FRONTEND, the name of an apt environment variable",
                            "frontend"),
                    sense(
                            "dist/package-check/src/test/java/org/fuin/porelo/packagecheck/InstallTest.java",
                            "DEBIAN_FRONTEND, the name of an apt environment variable",
                            "frontend"),
                    sense(
                            "dist/package-check/src/test/java/org/fuin/porelo/packagecheck/HostInstallTest.java",
                            "DEBIAN_FRONTEND, the name of an apt environment variable",
                            "frontend"),
                    sense(
                            "dist/package-check/src/main/java/org/fuin/porelo/packagecheck/Install.java",
                            "DEBIAN_FRONTEND, the name of an apt environment variable",
                            "frontend"),
                    sense(
                            "dist/package-check/src/main/java/org/fuin/porelo/packagecheck/ChannelLine.java",
                            "DEBIAN_FRONTEND, the name of an apt environment variable",
                            "frontend"),
                    sense(
                            "dist/dist-setup/porelo-setup.sh",
                            "DEBIAN_FRONTEND, the name of an apt environment variable",
                            "frontend"),
                    sense(
                            "core-file/src/test/java/org/fuin/porelo/core/project/file/ProjectFileFaultsTest.java",
                            "removed and outside keys of the project file, named to prove each is refused",
                            "issues",
                            "tracker"),
                    sense(
                            "core-file/src/main/java/org/fuin/porelo/core/project/file/Sections.java",
                            "removed and outside keys of the project file, refused by name",
                            "issues"),
                    sense(
                            "tasks-contract/src/test/java/org/fuin/porelo/wire/varlink/TasksContractTest.java",
                            "guards that the contract no longer holds the removed field names",
                            "issue"),
                    sense(
                            "docs-check/src/test/java/org/fuin/porelo/app/RightsPageTest.java",
                            "the role words a rights page must not hold, listed as a pattern",
                            "planner"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/task/ShownSvgTest.java",
                            "SVG filter element and attribute names such as feColorMatrix, and the matrix transform",
                            "matrix"),
                    sense(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/ShownSvg.java",
                            "SVG filter element and attribute names such as feColorMatrix, and the matrix transform",
                            "matrix"),
                    sense(
                            "builds/api/src/test/java/org/fuin/porelo/build/api/BuildTest.java",
                            "a build matrix of jobs, in the CI sense",
                            "matrix"),
                    sense(
                            "builds/api/src/main/java/org/fuin/porelo/build/api/Build.java",
                            "a build matrix of jobs, in the CI sense",
                            "matrix"),
                    sense(
                            "ci-check/src/test/java/org/fuin/porelo/ci/WholeSuiteProfileTest.java",
                            ".claude, the developer tool's own hidden directory",
                            "claude"),
                    sense(
                            "ci-check/src/test/java/org/fuin/porelo/ci/ToolModulesTest.java",
                            ".claude, the developer tool's own hidden directory",
                            "claude"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/CompositionBoundaryTest.java",
                            ".claude, the developer tool's own hidden directory",
                            "claude"),
                    sense(
                            "apps/app-test-support/src/test/java/org/fuin/porelo/app/testsupport/SocketPathsTest.java",
                            ".claude, the developer tool's own hidden directory",
                            "claude"),
                    sense(
                            "doc/project-file-details.md",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "doc/reach.md",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/test/resources/golden/Containerfile.uc",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/test/java/org/fuin/porelo/runtime/PodmanImagesTest.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/test/java/org/fuin/porelo/runtime/PodmanArgumentsTest.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/TaskRunnerVolumesTest.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/test/java/org/fuin/porelo/runtime/ContainerfileTest.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/main/java/org/fuin/porelo/runtime/PodmanImages.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/main/java/org/fuin/porelo/runtime/PodmanArguments.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "runtime/src/main/java/org/fuin/porelo/runtime/Containerfile.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "core/src/main/java/org/fuin/porelo/core/project/Limits.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "apps/app-egress/src/main/java/org/fuin/porelo/app/egress/Reach.java",
                            "OMP_NUM_THREADS, the OpenMP thread-count variable",
                            "omp"),
                    sense(
                            "apps/app-model/src/main/java/org/fuin/porelo/app/model/CredentialLifetime.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issue",
                            "issues"),
                    sense(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/CredentialWiring.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issue"),
                    sense(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskCertification.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskCheckCertificateCommand.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/CredentialSignIn.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/VaultPutCommand.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issue"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/GateServeHostPushTest.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issue"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/task/TaskCheckCertificateCommandTest.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issue",
                            "issues"),
                    sense(
                            "architecture-tests/src/test/java/org/fuin/porelo/app/ContainerNameShapeTest.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "changelog/unreleased/host-task-accounts-lent-tokens.yml",
                            "an unreleased entry describing an option, record or key that is being removed, or a verb 'issue'",
                            "issues"),
                    sense(
                            "ecosystems/api/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "supervisor/src/main/java/org/fuin/porelo/supervisor/ClientRegistration.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "supervisor/src/main/java/org/fuin/porelo/supervisor/TokenExchange.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "supervisor/src/main/java/org/fuin/porelo/supervisor/TokenPurchase.java",
                            "the verb 'issue' for handing out a credential, token or certificate",
                            "issues"),
                    sense(
                            "wire/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "wire-varlink/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "wire-adapter/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "tasks-contract/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "task-records/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "host-files/LICENSE",
                            "the licence's own text: 'issue' in its legal sense",
                            "issue"),
                    sense(
                            "CONTRIBUTING.md",
                            "the project's own contribution and reporting process and its metadata",
                            "issue",
                            "issues"),
                    sense(
                            "SECURITY.md",
                            "the project's own contribution and reporting process and its metadata",
                            "issue"),
                    sense(
                            "changelog/logchange-config.yml",
                            "the project's own contribution and reporting process and its metadata",
                            "issues"),
                    sense(
                            "pom.xml",
                            "the project's own contribution and reporting process and its metadata",
                            "issue",
                            "issues"),
                    sense(
                            "core-process/src/main/java/org/fuin/porelo/core/feature/Features.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "core-process/src/test/java/org/fuin/porelo/core/feature/FeatureLocksTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "core-process/src/test/java/org/fuin/porelo/core/feature/FeatureNeedsTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "apps/app-model/src/main/java/org/fuin/porelo/app/model/MachineInstallation.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix",
                            "sluice"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/model/MachineInstallationTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix",
                            "sluice"),
                    sense(
                            "apps/app/src/main/java/org/fuin/porelo/app/FeatureHoldersCommand.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/FeatureCommandsTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/messaging/FeatureUseTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/messaging/TransportFeatureTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "apps/app-task/src/test/java/org/fuin/porelo/app/task/EnrollingTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "daemon/src/test/java/org/fuin/porelo/daemon/MachineRequestsPinTest.java",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "tasks-contract/src/main/resources/varlink/org.fuin.porelo.Tasks1/50-machine.varlink",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "apps/app/src/main/java/org/fuin/porelo/app/PersonsClientPort.java",
                            "the agreed member and key that name the person's client port",
                            "matrix"),
                    sense(
                            "apps/app/src/test/java/org/fuin/porelo/app/PersonsClientPortTest.java",
                            "the agreed member and key that name the person's client port",
                            "matrix"),
                    sense(
                            "doc/commands-details.md",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix",
                            "sluice"),
                    sense(
                            "doc/commands.md",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "doc/feature-locks.md",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"),
                    sense(
                            "doc/transports.md",
                            "the installation's feature named matrix by the feature-lock and installation contracts, and the filter's package",
                            "matrix"));
}
