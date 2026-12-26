package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshAgentServer;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Runs the ssh-agent that signs for a task container.
 *
 * <p>The socket it creates is what gets bind-mounted into the container as {@code SSH_AUTH_SOCK}.
 * The key itself stays in this process: a container can ask for a signature and cannot obtain the
 * key that produces it.
 */
@Command(
        name = "agent",
        mixinStandardHelpOptions = true,
        description = "Runs an ssh-agent that signs with a key from the vault.")
public class VaultAgentCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Option(
            names = "--socket",
            paramLabel = "<path>",
            required = true,
            description = "Where to create the agent socket.")
    private Path socket;

    @Option(
            names = "--for",
            paramLabel = "<url>",
            description =
                    "The repository's address the command this agent serves is started for: git's"
                            + " need there - its instance, git, this person - finds the one ssh key"
                            + " that is lent, for that whole command.")
    private @Nullable String address;

    @Option(
            names = "--passphrase-command",
            paramLabel = "<command>",
            description = "Command whose first output line is the vault passphrase.")
    private @Nullable String passphraseCommand;

    @Option(
            names = "--systemd-credential",
            paramLabel = "<file>",
            description = "systemd-creds encrypted file holding the vault passphrase.")
    private @Nullable String systemdCredential;

    @Option(
            names = "--ephemeral",
            description = "Generates a throwaway key instead of reading the vault. For testing.")
    private boolean ephemeral;

    @Option(
            names = "--print-public-key",
            description = "Prints the public key in authorized_keys form and keeps running.")
    private boolean printPublicKey;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            description = "Writes this process's id here, so the poststop hook can reap it.")
    private @Nullable Path pidFile;

    @Option(
            names = "--seconds",
            paramLabel = "<n>",
            description = "Stop after this long. Zero means run until killed.")
    private int seconds;

    @Spec private CommandSpec spec;

    @Override
    public Integer call() throws Exception {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        // Before the key is read: this process holds its seed for as long as it serves, and a core
        // dump of it, or a debugger of the same user attached, is a copy of the key. Process-wide,
        // and kept for its life.
        org.fuin.porelo.core.hardening.ProcessHardening.disableDumping();
        final org.fuin.porelo.vault.AgentKey key;
        try {
            if (!ephemeral && address == null) {
                err.println("porelo: say which repository the key is for: --for <url>");
                err.flush();
                return 64;
            }
            key = ephemeral ? SigningKey.generate("porelo-ephemeral") : fromVault();
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }

        // Closed by a signal too, not only on return: a socket left behind reads as a live agent.
        try (SshAgentServer agent = new SshAgentServer(socket, List.of(key));
                Teardown closing = Teardown.arm(agent::close)) {

            if (printPublicKey) {
                out.println(key.authorizedKeysLine());
            }
            if (pidFile != null) {
                try {
                    org.fuin.porelo.wire.HelperPid.record(pidFile);
                } catch (java.io.IOException ex) {
                    err.println("porelo: cannot write " + pidFile + ": " + ex.getMessage());
                    err.flush();
                }
            }
            out.println("agent     " + agent.socketPath());
            out.flush();

            final Thread serving = Thread.ofVirtual().start(agent);
            if (seconds > 0) {
                serving.join(java.time.Duration.ofSeconds(seconds));
            } else {
                serving.join();
            }
            return 0;
        }
    }

    private org.fuin.porelo.vault.AgentKey fromVault() {
        final String url = java.util.Objects.requireNonNull(address);
        final NeedCredentials needs = new NeedCredentials(context);
        final org.fuin.porelo.core.credential.Credential found;
        try {
            found = needs.git(url, "push");
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new VaultException(String.valueOf(ex.getMessage()));
        }
        if (found == null
                || !"ssh-key".equals(found.kind())
                || found.source() != org.fuin.porelo.core.credential.Credential.Source.VAULT) {
            throw new VaultException("No ssh key in the vault is declared for that repository");
        }
        // The vault is opened for this command, then the key is taken only as bound to its record.
        final var entry = needs.secretOf(found, opener());
        if (entry == null) {
            throw new VaultException(
                    "The vault holds no secret for the credential declared for that repository");
        }
        // Any shape the vault holds: a seed from before, or a key file of whatever kind.
        return org.fuin.porelo.vault.StoredKey.of(entry.value(), found.id());
    }

    private VaultFile.Opener opener() {
        final var runner = new org.fuin.porelo.core.process.ProcessCommandRunner();
        return context.requireOpener(
                new org.fuin.porelo.vault.SystemdCredential(runner, systemdCredential),
                new org.fuin.porelo.vault.CommandPassphrase(runner, passphraseCommand));
    }
}
