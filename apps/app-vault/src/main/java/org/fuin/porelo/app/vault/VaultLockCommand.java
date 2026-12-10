package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.vault.KernelKeyring;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * Drops the cached passphrase, so the next command asks for it again.
 *
 * <p>A verb of its own rather than a flag on {@code unlock}, because an operator who wants the
 * vault shut does not go looking for the opposite command - and this is a security control, which
 * is the worst kind of thing to hide behind the option of its inverse.
 */
@Command(
        name = "lock",
        mixinStandardHelpOptions = true,
        description =
                "Drops the cached passphrase and shares; later vault openings need an unlock.")
public class VaultLockCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Forgets the cached passphrase and says what that did and did not do.
     *
     * <p>Shared with {@code unlock --forget}, which is the same operation under its older name.
     *
     * @param context Where the keyring name and the running tasks come from.
     * @param out Where to report.
     * @return Exit code. Zero whether or not anything was cached - the wanted state is "not
     *     cached", and it holds either way - and non-zero when the keyring could not say, because
     *     zero would let a script believe it had locked something.
     */
    public static int lock(PoreloContext context, PrintWriter out) {

        final KernelKeyring.Forgotten forgotten;
        try {
            forgotten = new VaultForgetting(context).forget();
        } catch (org.fuin.porelo.vault.VaultException ex) {
            out.println("could not release the host vault share: " + ex.getMessage());
            out.flush();
            return 70;
        }
        if (forgotten == KernelKeyring.Forgotten.UNKNOWN) {
            // Never reported as "nothing was cached": that is a claim about a secret nobody
            // checked, and the passphrase may still be sitting in the keyring.
            out.println(
                    "could not be established whether a passphrase is cached; the keyring did"
                            + " not answer. Check 'keyctl show @u' and try again, and treat the"
                            + " passphrase as still cached until it does.");
            out.flush();
            return 70;
        }
        out.println(
                forgotten == KernelKeyring.Forgotten.CLEARED
                        ? "locked    use 'porelo host unlock <host>' for a host vault, or unlock with the vault's passphrase or device"
                        : "nothing was cached");

        // Said only when it is true, and it changes what locking means: a running task's proxy read
        // its credential when it started and holds it in its own memory, where this cannot reach.
        // Stopping the task is what ends that.
        running(context, out);
        out.flush();
        return 0;
    }

    private static void running(PoreloContext context, PrintWriter out) {
        final long running =
                context.containers().poreloTasks().stream()
                        .filter(ContainerSummary::running)
                        .count();
        if (running > 0) {
            out.println(
                    "running   "
                            + running
                            + " task"
                            + (running == 1 ? "" : "s")
                            + " still hold the credential their proxy already read; stop them to end that");
        }
    }

    @Override
    public Integer call() {
        return lock(context, spec.commandLine().getOut());
    }
}
