package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps a new question to a person out of the product unless its wait stands in the step log. Harm:
 * a command that waits for a person overnight reads as one that hangs, and nobody sees which.
 *
 * <p>Each file that reads the console or standard input is listed as one that asks a person, or
 * with what it reads instead.
 */
class PersonWaitScanTest {

    private static final Pattern READ =
            Pattern.compile(
                    "System\\s*\\.\\s*console\\s*\\(|System\\s*\\.\\s*in\\b"
                            + "|(?:\\.|::)\\s*readLine\\b|(?:\\.|::)\\s*readPassword\\b"
                            + "|\\binput\\s*\\(\\)\\s*\\.\\s*stream\\s*\\(");

    private static final Pattern LOGGED = Pattern.compile("\\bPersonWait\\s*\\.\\s*(asked|begun)");

    /** Asks a person, each question as one wait. */
    private static final Set<String> ASKS =
            Set.of(
                    "apps/app-account/src/main/java/org/fuin/porelo/app/account/TerminalQuestions.java",
                    "apps/app-gate/src/main/java/org/fuin/porelo/app/gate/ApproveCommand.java",
                    "apps/app-model/src/main/java/org/fuin/porelo/app/model/TaskTarget.java",
                    "apps/app-organization/src/main/java/org/fuin/porelo/app/organization/HostGiveUpCommand.java",
                    "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskAttachCommand.java",
                    "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/HostStopSecretsCommand.java",
                    "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/VaultPutCommand.java",
                    "vault/src/main/java/org/fuin/porelo/vault/ConsolePassphrase.java");

    private static final String DATA = "data piped or typed in, with no question";

    private static final String FILE = "lines of a file, a program or a connection";

    private static final String TERMINAL = "only whether there is a terminal";

    private static final String HANDED = "hands standard input on";

    private static final String HOST = "the host's own program, which writes no step log";

    /** Reads without a question of Porelo's own, each with what it reads. */
    private static final Map<String, String> READS =
            Map.ofEntries(
                    Map.entry(
                            "apps/app-account/src/main/java/org/fuin/porelo/app/account/StandardInput.java",
                            HANDED),
                    Map.entry(
                            "apps/app-egress/src/main/java/org/fuin/porelo/app/egress/ShieldReadCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-egress/src/main/java/org/fuin/porelo/app/egress/ShieldWatchCommand.java",
                            FILE),
                    Map.entry(
                            "apps/app-gate/src/main/java/org/fuin/porelo/app/gate/CommitVerifyCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-gate/src/main/java/org/fuin/porelo/app/gate/GateCheckCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-gate/src/main/java/org/fuin/porelo/app/gate/GateEditCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-gate/src/main/java/org/fuin/porelo/app/gate/GateRejectCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-account/src/main/java/org/fuin/porelo/app/account/Offer.java",
                            TERMINAL),
                    Map.entry(
                            "apps/app-messaging/src/main/java/org/fuin/porelo/app/messaging/TalkReleaseCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-messaging/src/main/java/org/fuin/porelo/app/messaging/TalkSayCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-messaging/src/main/java/org/fuin/porelo/app/messaging/TalkTellCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-organization/src/main/java/org/fuin/porelo/app/organization/OrgReadKeyCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskCertifyCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskCheckCertificateCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskPortRelayCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskReadFolderCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskRunCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-task/src/main/java/org/fuin/porelo/app/task/TaskViewCommand.java",
                            HANDED),
                    Map.entry(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/CredentialsDeclareCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-identity/src/main/java/org/fuin/porelo/app/identity/BackupKeygen.java",
                            TERMINAL),
                    Map.entry(
                            "apps/app-cli/src/main/java/org/fuin/porelo/app/cli/VaultCredentialCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/VaultInitCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/VaultStdin.java",
                            DATA),
                    Map.entry(
                            "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/VaultUnlockCommand.java",
                            DATA),
                    Map.entry(
                            "apps/app/src/main/java/org/fuin/porelo/app/DaemonConnectCommand.java",
                            HANDED),
                    Map.entry(
                            "apps/app/src/main/java/org/fuin/porelo/app/DoctorCommand.java",
                            TERMINAL),
                    Map.entry(
                            "apps/app/src/main/java/org/fuin/porelo/app/FeatureTakeCommand.java",
                            FILE),
                    Map.entry("apps/app/src/main/java/org/fuin/porelo/app/PoreloCli.java", HANDED),
                    Map.entry(
                            "apps/app/src/main/java/org/fuin/porelo/app/ServiceConnectCommand.java",
                            HANDED),
                    Map.entry(
                            "apps/app/src/main/java/org/fuin/porelo/app/SetupCommand.java",
                            TERMINAL),
                    Map.entry(
                            "builds/api/src/main/java/org/fuin/porelo/build/api/AdapterProcess.java",
                            FILE),
                    Map.entry(
                            "containers/src/main/java/org/fuin/porelo/containers/PodmanEngine.java",
                            "what the program that carries a connection notes"),
                    Map.entry("hooks/src/main/java/org/fuin/porelo/hooks/NftHook.java", HANDED),
                    Map.entry("hooks/src/main/java/org/fuin/porelo/hooks/ReaderHook.java", HANDED),
                    Map.entry(
                            "hooks/src/main/java/org/fuin/porelo/hooks/SupervisorHook.java",
                            HANDED),
                    Map.entry("host/src/main/java/org/fuin/porelo/host/HostProject.java", HOST),
                    Map.entry("host/src/main/java/org/fuin/porelo/host/HostPush.java", HOST),
                    Map.entry("host/src/main/java/org/fuin/porelo/host/PoreloHost.java", HOST),
                    Map.entry(
                            "host/src/main/java/org/fuin/porelo/host/ProjectCentralCheck.java",
                            HOST),
                    Map.entry("host/src/main/java/org/fuin/porelo/host/PushCommitIds.java", HOST),
                    Map.entry(
                            "supervisor/src/main/java/org/fuin/porelo/supervisor/McpJournal.java",
                            FILE),
                    Map.entry(
                            "supervisor/src/main/java/org/fuin/porelo/supervisor/ProcNetTcp.java",
                            FILE),
                    Map.entry(
                            "vault/src/main/java/org/fuin/porelo/vault/Asterisks.java",
                            "the read with stars, within the wait of ConsolePassphrase"),
                    Map.entry(
                            "wire-adapter/src/main/java/org/fuin/porelo/wire/adapter/StarterWatch.java",
                            "only whether the program that started the adapter is still there"));

    @Test
    void everyFileThatReadsFromAPersonIsListedAndNoListedOneIsGone() throws IOException {
        final Set<String> listed = new TreeSet<>(ASKS);
        listed.addAll(READS.keySet());

        assertThat(reading(RepositoryFiles.root()).keySet())
                .as(
                        "files that read the console or standard input; a question to a person goes"
                                + " through PersonWait")
                .containsExactlyInAnyOrderElementsOf(listed);
    }

    @Test
    void everyFileThatAsksAPersonWritesTheWait() throws IOException {
        final Map<String, String> found = reading(RepositoryFiles.root());

        assertThat(ASKS)
                .allSatisfy(
                        file ->
                                assertThat(LOGGED.matcher(found.getOrDefault(file, "")).find())
                                        .as("%s begins a PersonWait", file)
                                        .isTrue());
    }

    @Test
    void aPlantedReadIsFoundAndOneInACommentIsNot(@TempDir final Path root) throws IOException {
        final Path folder = Files.createDirectories(root.resolve("apps/planted/src/main/java/p"));
        Files.writeString(
                folder.resolve("Asks.java"),
                "class Asks { String a() { return System.console().readLine(\"Go on?\"); } }");
        Files.writeString(
                folder.resolve("Hands.java"),
                "class Hands { Object a(java.io.BufferedReader in) { return (R) in::readLine; } }");
        Files.writeString(
                folder.resolve("Says.java"), "class Says { /* System.in is never read */ }");

        assertThat(reading(root).keySet())
                .containsExactly(
                        "apps/planted/src/main/java/p/Asks.java",
                        "apps/planted/src/main/java/p/Hands.java");
    }

    /** The files that read, by name, each with its code. */
    private static Map<String, String> reading(final Path root) throws IOException {
        final Map<String, String> found = new TreeMap<>();
        for (final Path file : MainSources.of(root)) {
            final String code = MainSources.code(file);
            if (READ.matcher(code).find()) {
                found.put(MainSources.name(root, file), code);
            }
        }
        return found;
    }
}
