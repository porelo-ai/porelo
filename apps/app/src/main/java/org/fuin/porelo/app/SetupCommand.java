package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.organization.OrgSetup;
import org.fuin.porelo.app.task.StartCheck;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.app.vault.ProviderSignIn;
import org.fuin.porelo.app.vault.VaultInitCommand;
import org.fuin.porelo.runtime.HookInstaller;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Makes this account ready to run tasks: the OCI hooks, the daemon, and - at a terminal - the
 * vault.
 *
 * <p><strong>One command for what belongs to the account</strong>, because a package installed as
 * root cannot do it: podman reads hook descriptors per user, the daemon is a user service that
 * starts in that user's session, and a vault is made with a passphrase that only a person at a
 * terminal may type. A wizard opens a terminal over ssh ({@code ssh -t}) and runs this; nobody has
 * to know the steps.
 *
 * <p><strong>Each step only when it is not done</strong>, so a run abandoned halfway and started
 * again does not fail on what already happened. Without a terminal the vault is left for later and
 * said so, never asked for in a way that fails: a script that runs this to register the hooks keeps
 * working.
 *
 * <p>Kept out of the package's install scripts on purpose. Writing into an operator's podman
 * configuration is host integration, not file installation, and it should happen when the operator
 * asks for it rather than as a side effect of {@code apt install}.
 */
@Command(
        name = "setup",
        mixinStandardHelpOptions = true,
        description =
                "Makes this account ready to run tasks: registers the hooks, starts the daemon and,"
                        + " at a terminal, creates the vault. Each only when it is not done yet.")
public class SetupCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The user service the package installs. */
    static final String DAEMON = "porelod";

    @Option(
            names = "--uninstall",
            description =
                    "Takes Porelo off this account: the daemon, the hooks, the vault, the settings,"
                            + " the copies of projects and the tasks. Changes nothing while"
                            + " something blocks it.")
    private boolean uninstall;

    @Option(
            names = "--hooks-only",
            description =
                    "Registers the hooks and nothing else, as setup did before it"
                            + " started the daemon and made the vault.")
    private boolean hooksOnly;

    @picocli.CommandLine.Mixin private final OrgSetup organization = new OrgSetup();

    /** Whether a person is at a terminal to type a passphrase; replaced in tests. */
    private java.util.function.BooleanSupplier terminal = () -> System.console() != null;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws Exception {
        if (organization.named()) {
            return organization.run(context, spec);
        }

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (uninstall && organization.json()) {
            return takeOffAnswer(out, err);
        }

        if (uninstall) {
            return takeOff(out, err);
        }

        final HookInstaller installer = context.hooks();

        if (!installer.binariesPresent()) {
            err.println(
                    "porelo: the hook binaries are not in " + context.paths().binaryDirectory());
            err.flush();
            return 69;
        }

        final java.util.List<Path> installed = installer.install();
        installed.forEach(file -> out.println("installed " + file));
        if (hooksOnly) {
            out.println();
            out.println("The hooks only fire for containers carrying Porelo's own annotation,");
            out.println("so other containers on this machine are unaffected.");
            out.flush();
            return 0;
        }
        out.println(
                "hooks     registered; they only fire for containers carrying Porelo's own annotation");
        daemon(out);
        final boolean vault = vault(out, err);
        credentials(out);
        GvisorReadiness.of(context)
                .rootCommand()
                .ifPresent(
                        command ->
                                out.println(
                                        "gvisor    a project asks for it; an administrator"
                                                + " installs it with '"
                                                + command
                                                + "'"));
        out.println();
        final java.util.List<String> missing =
                MachineReadiness.probesFor(context).stream()
                        .filter(probe -> probe.state() == Probe.State.MISSING)
                        .map(Probe::name)
                        .toList();
        if (missing.isEmpty() && vault) {
            out.println("Ready: this account can run tasks. 'porelo doctor' says more.");
        } else {
            out.println(
                    "Not ready yet"
                            + (missing.isEmpty() ? "" : ": " + String.join(", ", missing))
                            + (vault ? "" : (missing.isEmpty() ? ": " : "; ") + "no vault")
                            + ". 'porelo doctor' says what to do about each.");
        }
        out.flush();
        return 0;
    }

    /** Takes Porelo off this account, or names what blocks that. */
    private int takeOff(final PrintWriter out, final PrintWriter err) {
        final java.util.List<org.fuin.porelo.contracts.daemon.setup.Blocking> blocks;
        try {
            blocks = new AccountRemoval(AccountRemoval.Parts.of(context), out).run();
        } catch (java.io.IOException | RuntimeException ex) {
            out.flush();
            err.println(
                    "porelo: Porelo is not wholly taken off this account; once this is settled, run"
                            + " 'porelo setup --uninstall' again: "
                            + ex.getMessage());
            err.flush();
            return 69;
        }
        out.flush();
        if (blocks.isEmpty()) {
            return 0;
        }
        err.println("porelo: nothing was taken off, since this account still holds:");
        for (final var each : blocks) {
            err.println("  " + org.fuin.porelo.contracts.base.Json.write(each.toDocument()));
        }
        err.flush();
        return 7;
    }

    /** Prints the whole answer on one line, or nothing where the account cannot be read whole. */
    private int takeOffAnswer(final PrintWriter out, final PrintWriter err) {
        final String answer;
        try {
            answer =
                    org.fuin.porelo.contracts.base.Json.write(
                            new AccountTakeOff(AccountTakeOff.Parts.of(context))
                                    .answer()
                                    .toDocument());
        } catch (java.io.IOException | RuntimeException ex) {
            err.println(
                    "porelo: what this account holds cannot be read whole, so nothing is said of"
                            + " it: "
                            + ex.getMessage());
            err.flush();
            return 69;
        }
        out.print(answer + "\n");
        out.flush();
        return 0;
    }

    /**
     * Starts the daemon for good, unless it runs already.
     *
     * <p>Not a failure when it cannot: an account whose user manager is not reachable from here -
     * no lingering, no session - can still run a task from the command line, and is told what to
     * run instead; nor on a machine with no {@code systemctl} at all, such as a container.
     */
    private void daemon(final PrintWriter out) {
        try {
            startDaemon(out);
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            out.println(
                    "daemon    not started: "
                            + ex.getMessage()
                            + " - a task still runs from the command line");
        }
    }

    private void startDaemon(final PrintWriter out) {
        final org.fuin.porelo.core.process.CommandRunner runner = context.runner();
        if (runner.run(
                                org.fuin.porelo.core.process.Command.of(
                                        "systemctl", "--user", "is-active", "--quiet", DAEMON))
                        .exitCode()
                == 0) {
            out.println("daemon    already running");
            return;
        }
        final org.fuin.porelo.core.process.CommandResult started =
                runner.run(
                        org.fuin.porelo.core.process.Command.of(
                                "systemctl", "--user", "enable", "--now", DAEMON));
        if (started.exitCode() == 0) {
            out.println("daemon    started, and starts with this account from now on");
            return;
        }
        final String why =
                started.standardError()
                        .strip()
                        .lines()
                        .findFirst()
                        .orElse("exit " + started.exitCode());
        out.println(
                "daemon    not started: "
                        + why
                        + " - start it in this account's own session with"
                        + " 'systemctl --user enable --now "
                        + DAEMON
                        + "'");
    }

    /**
     * Says what opens a vault that has no passphrase slot, or {@code null} for one that has, or
     * whose header cannot be read, which is asked for as before.
     */
    private @org.jspecify.annotations.Nullable String opensWithoutPassphrase() {
        try {
            if (context.vault().hasPassphrase()) {
                return null;
            }
            return context.vault().isHostVault()
                    ? "only the person's key opens it: 'porelo host unlock <host> --host-key"
                            + " SHA256:... --login <account>' from their own machine"
                    : "an enrolled device opens it";
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            return null;
        }
    }

    /**
     * Makes the vault when there is none and a person is at a terminal to choose its passphrase.
     *
     * @return Whether there is a vault afterwards.
     */
    private boolean vault(final PrintWriter out, final PrintWriter err) {
        if (context.vault().exists()) {
            final String opens = opensWithoutPassphrase();
            if (opens != null) {
                // Nothing typed here opens it, so nobody is asked: refusing a passphrase it has no
                // slot for read like a failure of a setup that went well.
                out.println("vault     already there; " + opens);
                return true;
            }
            out.println("vault     already there");
            context.openerAsking(false, err);
            return true;
        }
        if (!terminal.getAsBoolean()) {
            // The one step nothing may do for a person. Said rather than attempted: without a
            // terminal the prompt fails as "no passphrase available", which reads as a fault of
            // Porelo's and is a missing -t.
            out.println(
                    "vault     none yet; it needs a passphrase typed at a terminal - run 'porelo setup' or"
                            + " 'porelo vault init' in one (over ssh: 'ssh -t')");
            return false;
        }
        out.println("vault     none yet; choose the passphrase that opens it");
        out.flush();
        final VaultInitCommand init = new VaultInitCommand();
        init.setContext(context);
        final picocli.CommandLine command = new picocli.CommandLine(init);
        command.setOut(out);
        command.setErr(err);
        return command.execute() == 0;
    }

    /**
     * Says, for each installed agent that needs a model provider's credential the vault does not
     * hold, how to give it one: the sign-in for Porelo first, a copy of the API key the agent holds
     * here as the alternative; and of one that ended and nothing renews, what a start says of it.
     * Neither is run and nobody is asked: both are the person's choice.
     */
    private void credentials(final PrintWriter out) {
        final boolean readable;
        try {
            readable = context.readableCredentials().isPresent();
        } catch (RuntimeException ex) {
            out.println("credential not checked: the vault cannot be read here");
            return;
        }
        if (!readable) {
            out.println(
                    "credential not checked: the vault is locked, so whether it holds what an"
                            + " installed agent needs cannot be answered; 'porelo vault unlock'");
            return;
        }
        try (var agents = context.agents()) {
            for (final var agent : agents.all()) {
                final CredentialChoice choice =
                        new CredentialChoice(context, null, null, agent.name());
                final SelectedProvider selection = choice.provider(agent);
                if (selection == null || choice.tokenVariable(agent) == null) {
                    continue;
                }
                final ProviderCredentials.Held held = choice.held(agent);
                if (choice.refusal() != null) {
                    continue;
                }
                if (held != null) {
                    final String ended =
                            StartCheck.endedForGood(context, agent, held, selection.definition());
                    if (ended != null) {
                        out.println("credential " + agent.name() + ": " + ended);
                    }
                    continue;
                }
                final var declared = agent.definition().provider();
                final AgentChoice.SignInWays ways =
                        AgentChoice.SignInWays.of(
                                agent.name(),
                                ProviderSignIn.of(
                                                context,
                                                agents,
                                                selection.definition(),
                                                agent.definition())
                                        .command(),
                                AgentChoice.importCommand(
                                        AgentChoice.found(context, agent),
                                        selection.name(),
                                        declared == null ? null : declared.defaultProvider()));
                out.println(
                        "credential "
                                + agent.name()
                                + " has none for '"
                                + choice.credentialLabel(agent)
                                + "'"
                                + (ways.none()
                                        ? "; 'porelo vault put "
                                                + choice.credentialLabel(agent)
                                                + "'"
                                        : "; " + ways.say()));
            }
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            out.println("credential not checked: " + ex.getMessage());
        }
    }

    /**
     * Replaces how a terminal is recognised, for a test.
     *
     * @param present Whether a person is at one.
     */
    void terminal(final java.util.function.BooleanSupplier present) {
        this.terminal = present;
    }
}
