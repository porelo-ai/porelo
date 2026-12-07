package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps a new start of {@code git}, {@code ssh}, its key tools, {@code scp}, {@code sftp} or {@code
 * curl} out of every main source file but the designated ones.
 *
 * <p>A source scan, since the program is a string literal that no class file shows. Comments are
 * stripped first. A file starts one of these programs when it holds the program's name, alone or as
 * an absolute path, as a literal and also a token that starts a process or hands a command to a
 * runner, where a constant that another class declares as such a literal, not private, counts as
 * the literal in a file that reads it qualified or by static import; when the literal is the first
 * argument, on a line of its own, of a call that builds a command line; or when a shell is given
 * {@code -c} and a script that names the program. The designated files may start them, each group
 * with its reason; every other file found today is a frozen exception, named by file, and a file
 * named here that no longer starts one fails. A file that names a program without starting it is
 * listed with what it does with the name, and fails when a line of it holds a program's literal
 * beside a start. The frozen and the named lists are bounded at today's sizes, so they only shrink.
 * Test tooling ({@code apps/app-test-support}, {@code acceptance/}) is out of scope.
 */
class ProcessStartScanTest {

    private static final String MAIN = "/src/main/java/";

    /** The programs, by name. */
    private static final String NAMES =
            "(git|ssh-keygen|ssh-keyscan|ssh-agent|ssh-add|ssh|scp|sftp|curl)";

    /** An absolute path's folders before a name, which the name is taken without. */
    private static final String FOLDERS = "(?:(?:/[A-Za-z0-9._+-]+)*/)?";

    /** A program's literal; its first group is the program's name. */
    private static final Pattern LITERAL = Pattern.compile("\"" + FOLDERS + NAMES + "\"");

    private static final Pattern START =
            Pattern.compile(
                    "ProcessBuilder|CommandRunner|Command\\.of|\\.exec\\(|HostPrograms"
                            + "|SystemProgram|checked\\(|GitSubprocess|new Command"
                            + "|\\.run\\(|\\.command\\(|runner\\(");

    /** A shell given {@code -c} and a script literal; its first group is the script. */
    private static final Pattern SHELL =
            Pattern.compile(
                    "\""
                            + FOLDERS
                            + "(?:sh|bash)\"\\s*,\\s*\"-c\"\\s*,\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** A program as a command word of a script; its first group is the program's name. */
    private static final Pattern COMMAND_WORD =
            Pattern.compile("(?:^|[\\s;&|(`])" + FOLDERS + NAMES + "(?=[\\s;&|)`]|$)");

    /** Today's size of the frozen list, which it may only fall below. */
    private static final int FROZEN_BOUND = 22;

    /** Today's size of the named list, which it may only fall below. */
    private static final int NAMED_BOUND = 15;

    /** The program as the first argument, on a line of its own, of a call that builds a command. */
    private static final Pattern FIRST_ARGUMENT =
            Pattern.compile(
                    "(?:Command\\.of|List\\.of|ProcessBuilder|asList|checked|this)\\(\\s*\\n\\s*\""
                            + FOLDERS
                            + NAMES
                            + "\",?\\s*\\n");

    /** Folders whose main code is test or acceptance tooling, not the product. */
    private static final List<String> OUT_OF_SCOPE =
            List.of("acceptance/", "apps/app-test-support/");

    private static final String GATE =
            "the gate is the one place Porelo reads and serves repositories";

    private static final String MIRROR = "the mirror: read-only views of the gate's mirror";

    private static final String TRANSPORT =
            "the transport: the one argv and the one lending wrapper through which git reaches a forge";

    private static final String ORGANIZATION =
            "the organization's Git adapter: the tree is a git repository, fetched with a lent key";

    private static final String HOST =
            "the host program runs git and ssh-keygen as the project's and the person's accounts";

    private static final String SIGNATURES =
            "ssh-keygen only reads: an allowed-signers file, a revocation list, whether it names a key";

    private static final String AGENT_KEYS =
            "a read of the account's ssh agent: ssh-add lists its public keys";

    private static final String VERSION =
            "a read of an installed program's version, which the readiness report asks";

    private static final String COMMIT_OBJECT =
            "a read of one commit object: git cat-file, for the key it was signed with";

    private static final String PINNED =
            "the one argv of an ssh connection that trusts only a pinned host key";

    private static final String GATHER =
            "the person's gathered push and pull: resolves the system git, which HostGatherFlow runs"
                    + " against the central forge with the person's token";

    private static final String CHECKOUT_READ =
            "git only reads a person's checkout and changes nothing in it";

    private static final String ARRIVAL_READ =
            "reads the arrived objects with git and verifies signatures with ssh-keygen, changing nothing";

    private static final String HOST_PUSH =
            "a task's gate passes its branch to the host's forge: sets and restores the mirror's"
                    + " porelo/<task> with git, and pushes over HostGitTransport's one argv";

    private static final String APPROVAL_READ =
            "its git starts only read the checkout and the gate's mirror; the work moves through"
                    + " the gate";

    private static final String HOOK_READ =
            "git only reads the checkout's git directory and core.hooksPath; the hook is written"
                    + " by Java";

    private static final String SCANNER_READ = "git only reads a scanner target's pinned tree";

    private static final String KEY_COPY =
            "ssh-keygen only reads or converts a copy of a key in a folder of the account's own,"
                    + " removed at once";

    private static final String HOST_KEY_READ =
            "ssh-keyscan reads the offered host key, checked against a pinned fingerprint; the share"
                    + " goes over PinnedHostSsh's one argv to the remote porelo vault";

    private static final String LOGIN_PROBE =
            "ssh only asks the forge which login a key has, with the host key pinned and a time"
                    + " limit, and git's user config is read";

    private static final String OWN_KEY =
            "ssh-keygen makes the person's own backup key at their terminal: it asks the passphrase"
                    + " itself and writes the file the person named";

    /** The files that may start one of the programs, each with its reason. */
    private static final Map<String, String> DESIGNATED =
            Map.ofEntries(
                    gate("Forwarder"),
                    gate("GitSubprocess"),
                    gate("LocalRepository"),
                    gate("MirrorAccess"),
                    gate("MirrorBackup"),
                    gate("MirrorRepository"),
                    gate("PendingReadings"),
                    gate("PendingReviewReader"),
                    gate("PinnedRepository"),
                    gate("SecretScan"),
                    gate("SignedArrivals"),
                    gate("UpstreamDistance"),
                    Map.entry(app("model", "MirrorFile"), MIRROR),
                    Map.entry(app("model", "MirrorTree"), MIRROR),
                    Map.entry(app("model", "HostGitTransport"), TRANSPORT),
                    Map.entry(app("model", "UnattendedGit"), TRANSPORT),
                    Map.entry(
                            "organization/git-tree"
                                    + MAIN
                                    + "org/fuin/porelo/organization/gittree/TreeRepository.java",
                            ORGANIZATION),
                    Map.entry(app("organization", "OrgFetchCommand"), ORGANIZATION),
                    Map.entry(app("base", "AgentPublicKeys"), AGENT_KEYS),
                    Map.entry(app("base", "AllowedSigner"), SIGNATURES),
                    Map.entry(app("base", "OpenSshFloor"), VERSION),
                    Map.entry(app("base", "PinnedHostSsh"), PINNED),
                    Map.entry(app("base", "Revocations"), SIGNATURES),
                    Map.entry(app("base", "SignedBy"), COMMIT_OBJECT),
                    Map.entry(app("project", "HostGatherPush"), GATHER),
                    Map.entry(
                            "apps/app" + MAIN + "org/fuin/porelo/app/MachineReadiness.java",
                            VERSION),
                    Map.entry(app("gate", "CheckoutApproval"), APPROVAL_READ),
                    Map.entry(app("gate", "GateCheckCommand"), CHECKOUT_READ),
                    Map.entry(app("gate", "GateProtectCommand"), HOOK_READ),
                    Map.entry(app("gate", "ScannerTargets"), SCANNER_READ),
                    Map.entry(app("gate", "HostArrivals"), ARRIVAL_READ),
                    Map.entry(app("gate", "HostPush"), HOST_PUSH),
                    Map.entry(app("vault", "CardVerifyCommand"), SIGNATURES),
                    Map.entry(app("vault", "HostIdentity"), KEY_COPY),
                    Map.entry(app("vault", "IdentityFacts"), SIGNATURES),
                    Map.entry(app("vault", "HostUnlockCommand"), HOST_KEY_READ),
                    Map.entry(app("vault", "IdentityProposeCommand"), LOGIN_PROBE),
                    Map.entry(app("vault", "VaultPutting"), KEY_COPY),
                    Map.entry(app("vault", "IdentityBackupKeyCommand"), OWN_KEY),
                    host("FollowPeople"),
                    host("HostIdentity"),
                    host("HostTaskCheck"),
                    host("ProjectAdvance"),
                    host("ProjectCentralCheck"),
                    host("ProjectMigration"),
                    host("ProjectReadKeys"),
                    host("ProjectRuntime"));

    /** The files that start one of the programs today and are not designated: they only go. */
    private static final Set<String> FROZEN =
            Stream.of(
                            apps(
                                    "model",
                                    "CredentialDeclarations",
                                    "ForgeIdentity",
                                    "HostKeys",
                                    "HostPullRequestReader",
                                    "HostReviewHeads",
                                    "LocalGit",
                                    "PushCredentialHelp",
                                    "TaskBase",
                                    "TaskTarget",
                                    "UpstreamProbe",
                                    "WorkOrigin"),
                            apps(
                                    "task",
                                    "AgentCertifier",
                                    "BuildStatus",
                                    "CommitSignatureCheck",
                                    "FirstStart",
                                    "ProjectTaking",
                                    "PullRequestPins",
                                    "RemoteStart",
                                    "ReviewerPin",
                                    "TaskCertifying",
                                    "TaskCheckCertificateCommand",
                                    "TaskSignatureCheck"))
                    .flatMap(Set::stream)
                    .collect(Collectors.toUnmodifiableSet());

    private static final String RUN_PLACE_CHECK = app("gate", "RunPlaceCheck");

    /** The files that name a program without starting it, each with what it does with the name. */
    private static final Map<String, String> NAMED =
            Map.ofEntries(
                    Map.entry(RUN_PLACE_CHECK, "ssh is a URL scheme, read for its default port"),
                    Map.entry(app("vault", "KeePassXcNeeds"), "ssh-agent is the name of a need"),
                    Map.entry(
                            app("vault", "KeePassXcKey"),
                            "ssh-agent is the name of a need, read from KeePassXcNeeds to filter"
                                    + " the needs; it starts the KeePassXC program only"),
                    Map.entry(
                            "gate" + MAIN + "org/fuin/porelo/gate/review/ReviewAnchors.java",
                            "git is the name of a parameter"),
                    Map.entry(
                            "host" + MAIN + "org/fuin/porelo/host/HostForgeCommands.java",
                            "git is the name of a mode"),
                    Map.entry(
                            "organization/git-tree"
                                    + MAIN
                                    + "org/fuin/porelo/organization/gittree/ProjectFile.java",
                            "ssh is the kind of an address"),
                    Map.entry(
                            "wire" + MAIN + "org/fuin/porelo/wire/adapter/AdapterDescription.java",
                            "git is a key of the adapter's description"),
                    Map.entry(
                            "runtime" + MAIN + "org/fuin/porelo/runtime/Containerfile.java",
                            "curl and git are packages the image installs"),
                    Map.entry(
                            app("organization", "OrgAccess"),
                            "git is the adapter the organization's tree is read with"),
                    Map.entry(
                            app("vault", "IdentityOrganization"),
                            "git is the adapter the organization's tree is read with"),
                    Map.entry(
                            "core" + MAIN + "org/fuin/porelo/core/project/file/FileYaml.java",
                            "git is a section of the project file"),
                    Map.entry(
                            "core"
                                    + MAIN
                                    + "org/fuin/porelo/core/project/file/ProjectFileCheck.java",
                            "git is a section of the project file"),
                    Map.entry(
                            "gate" + MAIN + "org/fuin/porelo/gate/GatePush.java",
                            "git is the name of a parameter; it runs git through GitSubprocess"),
                    Map.entry(
                            "host" + MAIN + "org/fuin/porelo/host/ForgeGate.java",
                            "git is the name of a mode"),
                    Map.entry(
                            "vault" + MAIN + "org/fuin/porelo/vault/VaultFile.java",
                            "ssh-agent is the name of a key slot"));

    /** A known starter, which the scan of this repository must find. */
    private static final String KNOWN_HIT = gate("GitSubprocess").getKey();

    @Test
    void noFileButTheDesignatedOnesStartsGitSshOrCurlBeyondTheFrozenOnes() {
        final Map<String, Scanned> found = scan(RepositoryFiles.root());
        print(found);

        assertThat(misfits(found, DESIGNATED.keySet(), FROZEN, NAMED.keySet()))
                .as(
                        "the files that start git, ssh or curl and are not listed, the listed"
                                + " files that no longer do, and the named ones that start")
                .isEmpty();
    }

    @Test
    void theFrozenAndTheNamedListsOnlyShrink() {
        holdsAtMost(FROZEN, FROZEN_BOUND, "the frozen list");
        holdsAtMost(NAMED.keySet(), NAMED_BOUND, "the named list");
    }

    @Test
    void aFrozenOrNamedListAboveItsBoundFails() {
        assertThatThrownBy(() -> holdsAtMost(plusOne(FROZEN), FROZEN_BOUND, "the frozen list"))
                .as("the frozen list with one entry more")
                .hasMessageContaining("the frozen list only shrinks");
        assertThatThrownBy(
                        () -> holdsAtMost(plusOne(NAMED.keySet()), NAMED_BOUND, "the named list"))
                .as("the named list with one entry more")
                .hasMessageContaining("the named list only shrinks");
    }

    @Test
    void theListsDoNotOverlap() {
        assertThat(FROZEN)
                .as("frozen and designated")
                .doesNotContainAnyElementsOf(DESIGNATED.keySet());
        assertThat(NAMED.keySet())
                .as("named and designated or frozen")
                .doesNotContainAnyElementsOf(DESIGNATED.keySet())
                .doesNotContainAnyElementsOf(FROZEN);
    }

    @Test
    void theScanFindsAKnownStarter() {
        assertThat(scan(RepositoryFiles.root()))
                .as("the scan of this repository")
                .containsKey(KNOWN_HIT);
        assertThat(scan(RepositoryFiles.root()).get(KNOWN_HIT).programs())
                .as("the programs of the known starter")
                .containsExactly("git");
    }

    @Test
    void aListedFileThatStartsNothingFails() {
        final String listed = "module" + MAIN + "Gone.java";

        assertThat(misfits(Map.of(), Set.of(listed), Set.of(), Set.of()))
                .as("the misfits of a listed file the scan does not find")
                .containsExactly("listed, but starts none: " + listed);
    }

    @Test
    void aNamedFileThatStartsAProgramFails(@TempDir final Path directory) throws IOException {
        final String named =
                plant(
                        directory,
                        "Named.java",
                        "class Named {\n"
                                + "  String scheme = \"ssh\";\n"
                                + "  Object p = new ProcessBuilder(\"git\");\n}\n");

        assertThat(misfits(scan(directory), Set.of(), Set.of(), Set.of(named)))
                .as("the misfits of a named file that starts git")
                .containsExactly("named, but starts on line 3: " + named);
    }

    @Test
    void aFileThatOnlyNamesAProgramFailsWhenItIsTakenOffTheNamedList() {
        final Map<String, Scanned> found = scan(RepositoryFiles.root());
        final Set<String> named = new TreeSet<>(NAMED.keySet());
        named.remove(RUN_PLACE_CHECK);

        assertThat(misfits(found, DESIGNATED.keySet(), FROZEN, named))
                .as("the misfits with RunPlaceCheck taken off the named list")
                .containsExactly("not listed: " + RUN_PLACE_CHECK);
    }

    @Test
    void aPlantedFileThatStartsGitFails(@TempDir final Path directory) throws IOException {
        final Path source =
                RepositoryFiles.root()
                        .resolve(
                                "architecture-tests/src/test/java/org/fuin/porelo/app/"
                                        + "PlantedGitStart.java");
        final String planted = "module" + MAIN + "PlantedGitStart.java";
        Files.createDirectories(directory.resolve(planted).getParent());
        Files.copy(source, directory.resolve(planted));

        final Map<String, Scanned> found = scan(directory);

        assertThat(misfits(found, DESIGNATED.keySet(), FROZEN, Set.of()))
                .as("the misfits of a folder with the planted file")
                .contains("not listed: " + planted);
    }

    @Test
    void theScanFindsTheProgramAsTheFirstArgumentOnALineOfItsOwnAndLeavesCommentsAlone(
            @TempDir final Path directory) throws IOException {
        plant(
                directory,
                "Spread.java",
                "class Spread {\n  java.util.List<String> argv() {\n    return java.util.List.of(\n"
                        + "        \"ssh\",\n        \"-V\");\n  }\n}\n");
        plant(
                directory,
                "Commented.java",
                "class Commented {\n  // Command.of(\"git\", \"status\")\n"
                        + "  /** new ProcessBuilder(\"curl\") */\n}\n");
        plant(directory, "Unstarted.java", "class Unstarted {\n  String scheme = \"ssh\";\n}\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder with planted files")
                .containsOnly(Map.entry("module" + MAIN + "Spread.java", List.of("ssh")));
    }

    @Test
    void theScanFindsAProgramHandedToARunner(@TempDir final Path directory) throws IOException {
        final String runs =
                plant(
                        directory,
                        "Runs.java",
                        "class Runs {\n  void go(Host c) {\n"
                                + "    c.run(java.util.List.of(\"git\", \"push\"));\n  }\n}\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder with a planted start through a runner")
                .containsOnly(Map.entry(runs, List.of("git")));
    }

    @Test
    void theScanFindsAnAbsolutePathAndTakesTheProgramsName(@TempDir final Path directory)
            throws IOException {
        final String local =
                plant(
                        directory,
                        "Local.java",
                        "class Local { Object c = Command.of(\"/usr/local/bin/git\"); }\n");
        final String bin =
                plant(
                        directory,
                        "Bin.java",
                        "class Bin { Object p = new ProcessBuilder(\"/bin/ssh\", \"-V\"); }\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder with planted absolute paths")
                .containsOnly(Map.entry(local, List.of("git")), Map.entry(bin, List.of("ssh")));
    }

    @Test
    void theScanFindsAProgramInAShellsScript(@TempDir final Path directory) throws IOException {
        final String shell =
                plant(
                        directory,
                        "Shell.java",
                        "class Shell { Object c = java.util.List.of(\"sh\", \"-c\","
                                + " \"cd /tmp && git status\"); }\n");
        final String bash =
                plant(
                        directory,
                        "Bash.java",
                        "class Bash { Object c = java.util.List.of(\"/bin/bash\", \"-c\","
                                + " \"echo marker; /usr/bin/ssh -V\"); }\n");
        plant(
                directory,
                "Echo.java",
                "class Echo { Object c = java.util.List.of(\"sh\", \"-c\", \"echo marker\"); }\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder with planted shell scripts")
                .containsOnly(Map.entry(shell, List.of("git")), Map.entry(bash, List.of("ssh")));
    }

    @Test
    void theScanKeepsTheCodeAfterABlockCommentOnItsLine(@TempDir final Path directory)
            throws IOException {
        final String after =
                plant(
                        directory,
                        "After.java",
                        "class After {\n  /* a note */ Object c = Command.of(\"git\");\n}\n");
        plant(
                directory,
                "Inside.java",
                "class Inside {\n  Object c = Command.of(\"echo\"); /* Command.of(\"git\") */\n"
                        + "  String url = \"http://example.org/ssh\"; // \"curl\"\n}\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder with planted comments")
                .containsOnly(Map.entry(after, List.of("git")));
    }

    @Test
    void aStartThatTakesTheProgramFromAnotherClassesConstantFails(@TempDir final Path directory)
            throws IOException {
        plant(directory, "Names.java", "class Names { static final String VCS = \"git\"; }\n");
        final String starter =
                plant(
                        directory,
                        "Starter.java",
                        "class Starter { Object p = new ProcessBuilder(Names.VCS, \"status\"); }\n");

        assertThat(misfits(scan(directory), Set.of(), Set.of(), Set.of()))
                .as("the misfits of a starter that reads the program from another class")
                .containsExactly("not listed: " + starter);
        assertThat(programs(scan(directory)))
                .as("the programs of the folder")
                .containsOnly(Map.entry(starter, List.of("git")));
    }

    @Test
    void aStartThatImportsTheConstantStaticallyIsFound(@TempDir final Path directory)
            throws IOException {
        plant(
                directory,
                "Names.java",
                "package module;\npublic class Names { public static final String KEYGEN ="
                        + " \"/usr/bin/ssh-keygen\"; }\n");
        final String single =
                plant(
                        directory,
                        "Single.java",
                        "import static module.Names.KEYGEN;\n"
                                + "class Single { Object c = Command.of(KEYGEN, \"-l\"); }\n");
        final String all =
                plant(
                        directory,
                        "All.java",
                        "import static module.Names.*;\n"
                                + "class All { Object c = Command.of(KEYGEN, \"-l\"); }\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder whose starters import the constant")
                .containsOnly(
                        Map.entry(single, List.of("ssh-keygen")),
                        Map.entry(all, List.of("ssh-keygen")));
    }

    @Test
    void aConstantThatIsOnlyReadOrIsPrivateIsNotAStart(@TempDir final Path directory)
            throws IOException {
        plant(
                directory,
                "Names.java",
                "class Names {\n  static final String VCS = \"git\";\n"
                        + "  private static final String HIDDEN = \"curl\";\n}\n");
        plant(directory, "Reads.java", "class Reads { String name = Names.VCS; }\n");
        // The compiler refuses this read of a private constant, so it can start nothing.
        plant(
                directory,
                "Other.java",
                "class Other { Object p = new ProcessBuilder(Names.HIDDEN); }\n");

        assertThat(scan(directory)).as("the scan of a folder with no start of a program").isEmpty();
    }

    @Test
    void aNamedFileThatStartsThroughAnotherClassesConstantFails(@TempDir final Path directory)
            throws IOException {
        plant(directory, "Names.java", "class Names { static final String VCS = \"git\"; }\n");
        final String named =
                plant(
                        directory,
                        "Named.java",
                        "class Named {\n  Object p = new ProcessBuilder(Names.VCS);\n}\n");

        assertThat(misfits(scan(directory), Set.of(), Set.of(), Set.of(named)))
                .as("the misfits of a named file that starts through a constant")
                .containsExactly("named, but starts on line 2: " + named);
    }

    @Test
    void theScanFindsAFileAtTheRootsSourceFolder(@TempDir final Path directory) throws IOException {
        final Path file = directory.resolve("src/main/java/X.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class X { Object c = Command.of(\"git\"); }\n");

        assertThat(programs(scan(directory)))
                .as("the scan of a folder whose own source folder holds a start")
                .containsOnly(Map.entry("src/main/java/X.java", List.of("git")));
    }

    @Test
    void theScanLeavesTheTestToolingOut(@TempDir final Path directory) throws IOException {
        for (final String module :
                List.of("acceptance/legs", "apps/app-test-support", "apps/app")) {
            final Path file = directory.resolve(module + MAIN + "Kit.java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "class Kit { Object c = Command.of(\"git\"); }\n");
        }

        assertThat(scan(directory))
                .as("the scan of the test tooling and of an app beside it")
                .containsOnlyKeys("apps/app" + MAIN + "Kit.java");
    }

    /**
     * The files that start a program and are not listed, and the listed files the scan no longer
     * finds, each with what is wrong with it.
     */
    private static List<String> misfits(
            final Map<String, Scanned> scanned,
            final Set<String> designated,
            final Set<String> frozen,
            final Set<String> named) {
        final Set<String> found = scanned.keySet();
        final Set<String> listed = new TreeSet<>(designated);
        listed.addAll(frozen);
        listed.addAll(named);
        final List<String> misfits = new ArrayList<>();
        new TreeSet<>(found)
                .stream()
                        .filter(file -> !listed.contains(file))
                        .forEach(file -> misfits.add("not listed: " + file));
        listed.stream()
                .filter(file -> !found.contains(file))
                .forEach(file -> misfits.add("listed, but starts none: " + file));
        new TreeSet<>(named)
                .stream()
                        .filter(found::contains)
                        .forEach(
                                file ->
                                        scanned.get(file)
                                                .startLines()
                                                .forEach(
                                                        line ->
                                                                misfits.add(
                                                                        "named, but starts on line "
                                                                                + line
                                                                                + ": "
                                                                                + file)));
        return misfits;
    }

    /** Prints the exact set the scan found, by what the lists say of each file. */
    private static void print(final Map<String, Scanned> found) {
        final Map<String, List<String>> by = new TreeMap<>();
        found.keySet()
                .forEach(
                        file ->
                                by.computeIfAbsent(
                                                DESIGNATED.containsKey(file)
                                                        ? "designated"
                                                        : FROZEN.contains(file)
                                                                ? "frozen"
                                                                : NAMED.containsKey(file)
                                                                        ? "named, not started"
                                                                        : "not listed",
                                                key -> new ArrayList<>())
                                        .add(file + " " + found.get(file).programs()));
        by.forEach(
                (kind, files) -> {
                    System.out.println(
                            "Process starts of git, ssh or curl, " + kind + ": " + files.size());
                    files.stream().sorted().forEach(file -> System.out.println("  " + file));
                });
    }

    /** Writes a planted source file and returns its path below the folder. */
    private static String plant(final Path directory, final String name, final String text)
            throws IOException {
        final String path = "module" + MAIN + name;
        final Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return path;
    }

    /** Fails unless the list holds at most its bound, saying that it only shrinks. */
    private static void holdsAtMost(
            final Collection<String> list, final int bound, final String name) {
        assertThat(list.size())
                .as("%s only shrinks: it holds at most %d entries", name, bound)
                .isLessThanOrEqualTo(bound);
    }

    private static Set<String> plusOne(final Set<String> list) {
        final Set<String> more = new TreeSet<>(list);
        more.add("module" + MAIN + "Added.java");
        return more;
    }

    private static Map<String, List<String>> programs(final Map<String, Scanned> found) {
        return found.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().programs()));
    }

    /**
     * What the scan found in a file: the programs it starts, by name, and the lines where a
     * program's literal meets a start.
     */
    private record Scanned(List<String> programs, List<Integer> startLines) {}

    /** Every main source file that starts one of the programs, with the programs it names. */
    private static Map<String, Scanned> scan(final Path root) {
        try {
            final Map<String, Scanned> found = new HashMap<>();
            final List<Constant> constants = constants(root);
            RepositoryFiles.of(root).stream()
                    .filter(file -> isMainSource(root, file))
                    .forEach(
                            file -> {
                                final Scanned scanned = scanned(file, constants);
                                if (!scanned.programs().isEmpty()) {
                                    found.put(
                                            root.relativize(file).toString().replace('\\', '/'),
                                            scanned);
                                }
                            });
            return found;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * A constant that holds a program's name, declared in a main source file and not private: the
     * class that declares it, its name and the program.
     */
    private record Constant(String owner, String name, String program) {

        /** A reference to the constant from another class: qualified, or by static import. */
        Pattern reference(final String code) {
            final String qualified = "\\b" + owner + "\\." + name + "\\b";
            final boolean imported =
                    Pattern.compile(
                                    "import\\s+static\\s+[\\w.]*\\b"
                                            + owner
                                            + "\\.(?:"
                                            + name
                                            + "|\\*)\\s*;")
                            .matcher(code)
                            .find();
            return Pattern.compile(imported ? qualified + "|\\b" + name + "\\b" : qualified);
        }
    }

    /** A static final String constant that holds a program's name. */
    private static final Pattern CONSTANT =
            Pattern.compile(
                    "((?:public|protected|private)\\s+)?static\\s+final\\s+String\\s+(\\w+)"
                            + "\\s*=\\s*\""
                            + FOLDERS
                            + NAMES
                            + "\"\\s*;");

    /** The constants of every main source file that hold a program's name and others can read. */
    private static List<Constant> constants(final Path root) throws IOException {
        final List<Constant> constants = new ArrayList<>();
        RepositoryFiles.of(root).stream()
                .filter(file -> Files.isRegularFile(file))
                .filter(file -> file.toString().endsWith(".java"))
                .filter(
                        file ->
                                ("/" + root.relativize(file).toString().replace('\\', '/'))
                                        .contains(MAIN))
                .forEach(
                        file -> {
                            final String owner = file.getFileName().toString().replace(".java", "");
                            final Matcher declared = CONSTANT.matcher(code(file));
                            while (declared.find()) {
                                if (!"private ".equals(declared.group(1))) {
                                    constants.add(
                                            new Constant(
                                                    owner, declared.group(2), declared.group(3)));
                                }
                            }
                        });
        return constants;
    }

    private static String code(final Path file) {
        try {
            return stripped(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static boolean isMainSource(final Path root, final Path file) {
        final String path = root.relativize(file).toString().replace('\\', '/');
        return Files.isRegularFile(file)
                && path.endsWith(".java")
                && ("/" + path).contains(MAIN)
                && OUT_OF_SCOPE.stream().noneMatch(path::startsWith);
    }

    /**
     * What a file starts, with comments stripped first; no programs when it starts none. A
     * program's name that another class declares as a constant counts as named where the file reads
     * that constant, qualified or by static import.
     */
    private static Scanned scanned(final Path file, final List<Constant> constants) {
        final String code = code(file);
        final String own = file.getFileName().toString().replace(".java", "");
        final Set<String> named = new TreeSet<>();
        final Matcher literal = LITERAL.matcher(code);
        while (literal.find()) {
            named.add(literal.group(1));
        }
        final List<Pattern> references = new ArrayList<>();
        for (final Constant constant : constants) {
            if (!constant.owner().equals(own)) {
                final Pattern reference = constant.reference(code);
                if (reference.matcher(code).find()) {
                    named.add(constant.program());
                    references.add(reference);
                }
            }
        }
        final Set<String> scripted = new TreeSet<>();
        final Matcher shell = SHELL.matcher(code);
        while (shell.find()) {
            final Matcher word = COMMAND_WORD.matcher(shell.group(1));
            while (word.find()) {
                scripted.add(word.group(1));
            }
        }
        final boolean starts =
                !named.isEmpty() && START.matcher(code).find()
                        || FIRST_ARGUMENT.matcher(code).find();
        final Set<String> programs = new TreeSet<>(scripted);
        if (starts) {
            programs.addAll(named);
        }
        final List<Integer> lines = new ArrayList<>();
        final String[] each = code.split("\n", -1);
        for (int index = 0; index < each.length; index++) {
            final String line = each[index];
            if ((LITERAL.matcher(line).find()
                                    || references.stream()
                                            .anyMatch(ref -> ref.matcher(line).find()))
                            && START.matcher(line).find()
                    || SHELL.matcher(line).find()) {
                lines.add(index + 1);
            }
        }
        return new Scanned(List.copyOf(programs), List.copyOf(lines));
    }

    /**
     * The code without its comments, each replaced by nothing but the line breaks it spans, so line
     * numbers hold; string, character and text block literals are kept as they are.
     */
    static String stripped(final String text) {
        final StringBuilder code = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            final char at = text.charAt(index);
            if (text.startsWith("\"\"\"", index)) {
                final int end = text.indexOf("\"\"\"", index + 3);
                final int stop = end < 0 ? text.length() : end + 3;
                code.append(text, index, stop);
                index = stop;
            } else if (at == '"' || at == '\'') {
                int end = index + 1;
                while (end < text.length() && text.charAt(end) != at && text.charAt(end) != '\n') {
                    end += text.charAt(end) == '\\' ? 2 : 1;
                }
                final int stop = Math.min(end + 1, text.length());
                code.append(text, index, stop);
                index = stop;
            } else if (text.startsWith("//", index)) {
                final int end = text.indexOf('\n', index);
                index = end < 0 ? text.length() : end;
            } else if (text.startsWith("/*", index)) {
                final int end = text.indexOf("*/", index + 2);
                final int stop = end < 0 ? text.length() : end + 2;
                text.substring(index, stop)
                        .chars()
                        .filter(character -> character == '\n')
                        .forEach(character -> code.append('\n'));
                index = stop;
            } else {
                code.append(at);
                index++;
            }
        }
        return code.toString();
    }

    private static Map.Entry<String, String> gate(final String name) {
        return Map.entry("gate" + MAIN + "org/fuin/porelo/gate/" + name + ".java", GATE);
    }

    private static Map.Entry<String, String> host(final String name) {
        return Map.entry("host" + MAIN + "org/fuin/porelo/host/" + name + ".java", HOST);
    }

    private static String app(final String area, final String name) {
        return "apps/app-" + area + MAIN + "org/fuin/porelo/app/" + area + "/" + name + ".java";
    }

    private static Set<String> apps(final String area, final String... names) {
        return Stream.of(names)
                .map(name -> app(area, name))
                .collect(Collectors.toUnmodifiableSet());
    }
}
