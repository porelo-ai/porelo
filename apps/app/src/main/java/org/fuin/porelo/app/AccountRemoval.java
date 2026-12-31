package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.VaultForgetting;
import org.fuin.porelo.contracts.daemon.setup.Blocking;
import org.fuin.porelo.core.config.RealAccount;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.HookInstaller;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.vault.KernelKeyring;

/**
 * Takes Porelo off this account: the daemon, the hooks, the tasks with their containers and images,
 * and Porelo's folders with the vault, the settings and the copies of projects.
 *
 * <p>What blocks is judged under the locks that every start, every claim of a task's name and every
 * push that is passed on take, and they are held until the end, so nothing begins in between.
 * <strong>A run that broke off is run again</strong>: each step leaves what the next run judges by.
 */
final class AccountRemoval {

    /**
     * What it works with.
     *
     * @param answer Says what blocks.
     * @param vault The vault the account uses.
     * @param owner Who has to own a folder that is removed.
     * @param runner Runs {@code systemctl}.
     * @param hooks The hooks of the account's podman.
     * @param containers The account's containers.
     * @param images The account's images, where the runtime has them.
     * @param reservations The names of tasks.
     * @param holds The locks of the starts.
     * @param helpers Ends what is left of the helpers of a task that has ended.
     * @param directories The directories of this host tasks had.
     * @param secrets Forgets what the keyring and a daemon still running hold of the vault.
     */
    record Parts(
            AccountTakeOff answer,
            Path vault,
            Path socket,
            UserPrincipal owner,
            CommandRunner runner,
            HookInstaller hooks,
            TaskContainers containers,
            Optional<TaskImages> images,
            TaskReservations reservations,
            StartsHolds holds,
            Function<String, RunAnswer> helpers,
            HostDirectories directories,
            Supplier<KernelKeyring.Forgotten> secrets) {

        static Parts of(final PoreloContext context) throws IOException {
            final AccountTakeOff.Parts read = AccountTakeOff.Parts.of(context);
            return new Parts(
                    new AccountTakeOff(read),
                    context.paths().vault().vaultFile(),
                    context.paths().daemonSocket(),
                    read.owner(),
                    context.runner(),
                    context.hooks(),
                    context.containers(),
                    context.images(),
                    read.reservations(),
                    new StartsHolds(context),
                    TaskRunner.of(context)::reapOrphans,
                    HostDirectories.of(context),
                    new VaultForgetting(context)::forget);
        }
    }

    private final Parts parts;

    private final PrintWriter out;

    AccountRemoval(final Parts parts, final PrintWriter out) {
        this.parts = parts;
        this.out = out;
    }

    /**
     * Takes Porelo off, unless something blocks it.
     *
     * @return What blocks, with nothing changed; empty when Porelo is off this account.
     * @throws IOException When something cannot be read whole or removed.
     */
    List<Blocking> run() throws IOException {
        for (final Path folder : parts.answer().roots()) {
            // A test that names no runtime folder of its own is given the real account's.
            if (RealAccount.refused() && folder.startsWith("/run/user")) {
                throw RealAccount.refusal("the removal of " + folder);
            }
        }
        // Before the first lock, whose file would be made through a folder that is a link.
        final List<Blocking> before = parts.answer().answer().blocks();
        if (!before.isEmpty()) {
            return before;
        }
        // In the order a start takes them, so neither waits for the other for ever.
        return parts.holds()
                .unlessHeld(
                        () ->
                                parts.reservations()
                                        .locked(() -> holding(parts.answer().pushLocks())));
    }

    /** Goes on once the push locks are held too. */
    private List<Blocking> holding(final List<Path> locks) throws IOException {
        if (locks.isEmpty()) {
            return judged();
        }
        return FileLocks.holding(locks.getFirst(), () -> holding(locks.subList(1, locks.size())));
    }

    private List<Blocking> judged() throws IOException {
        final List<Blocking> blocks = parts.answer().answer().blocks();
        if (!blocks.isEmpty()) {
            return blocks;
        }
        daemon();
        if (daemonAnswers()) {
            throw new IOException(
                    "a daemon still answers on "
                            + parts.socket()
                            + ", though its unit is stopped or not there, so nothing was removed;"
                            + " stop it first");
        }
        if (parts.secrets().get() == KernelKeyring.Forgotten.UNKNOWN) {
            throw new IOException("the keyring did not say whether it still holds the vault's key");
        }
        for (final Path file : parts.hooks().uninstall()) {
            out.println("removed   " + file);
        }
        containers();
        // Before the folder with its records goes: nothing could take those rights back after it.
        for (final String elsewhere : parts.directories().settleAll()) {
            out.println(
                    "kept      the rights tasks had in "
                            + elsewhere
                            + ", which is not there any more");
        }
        images();
        // Resolved while it is there: a vault that is a link stays where the link points.
        final Path vault = Files.exists(parts.vault()) ? parts.vault().toRealPath() : parts.vault();
        for (final Path folder : parts.answer().roots()) {
            if (OwnFolder.remove(folder, parts.owner())) {
                out.println("removed   " + folder);
            }
        }
        if (Files.exists(vault)) {
            out.println("kept      " + vault + ", a vault outside Porelo's own folder");
        }
        out.println("Porelo is off this account.");
        return List.of();
    }

    /** Stops the daemon and takes its unit out of what starts with the account. */
    private void daemon() throws IOException {
        final CommandResult unit;
        try {
            unit =
                    parts.runner()
                            .run(
                                    Command.of(
                                            "systemctl",
                                            "--user",
                                            "show",
                                            "--property=LoadState",
                                            "--value",
                                            SetupCommand.DAEMON));
        } catch (final CommandException ex) {
            if (ex.getCause() instanceof IOException && !ex.timedOut()) {
                // No systemctl, so no unit; a daemon started by hand is found by what follows.
                return;
            }
            throw ex;
        }
        if (!unit.successful()) {
            throw new IOException(
                    "systemctl did not say whether the daemon runs: "
                            + unit.standardError().strip());
        }
        if (unit.trimmedOutput().equals("not-found")) {
            return;
        }
        parts.runner()
                .runOrFail(
                        Command.of("systemctl", "--user", "disable", "--now", SetupCommand.DAEMON));
        out.println("daemon    stopped, and no longer starts with this account");
    }

    /** Whether a daemon takes a connection, started by hand or left behind by its unit. */
    private boolean daemonAnswers() throws IOException {
        if (!Files.exists(parts.socket(), LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            return channel.connect(UnixDomainSocketAddress.of(parts.socket()));
        } catch (final ConnectException ex) {
            // The file is left of a daemon that is gone.
            return false;
        }
    }

    /** Removes the containers a record or a label of Porelo's names, and no other. */
    private void containers() throws IOException {
        for (final ContainerSummary task : parts.containers().poreloTasks()) {
            if (parts.helpers().apply(task.name()) != RunAnswer.ENDED) {
                throw new IOException("the runtime did not say that " + task.name() + " has ended");
            }
            // Retired first: a claim whose container is gone reads as an unfinished start, which
            // would block the run after one that broke off here.
            parts.reservations().retire(task.name());
            remove(task.name());
        }
        for (final Map.Entry<String, String> login :
                parts.containers().loginContainers(AgentLogin.AGENT_LABEL).entrySet()) {
            if (!login.getValue().isBlank()) {
                remove(login.getKey());
            }
        }
    }

    private void remove(final String container) throws IOException {
        final String refused = parts.containers().forceRemove(container);
        if (refused != null) {
            throw new IOException(container + " was not removed: " + refused);
        }
        out.println("removed   container " + container);
    }

    /** Removes the images that carry the recipe Porelo writes into each it builds. */
    private void images() {
        if (parts.images().isEmpty()) {
            return;
        }
        final TaskImages images = parts.images().get();
        for (final Map.Entry<String, Optional<String>> each : images.recipes().entrySet()) {
            final String image = each.getKey();
            if (each.getValue().isEmpty()) {
                out.println("kept      image " + image + ", which carries no mark of Porelo's");
                continue;
            }
            out.println(
                    images.removeUnused(image)
                            ? "removed   image " + image
                            : "kept      image "
                                    + image
                                    + ", which podman does not remove; a container of yours may"
                                    + " use it");
        }
    }
}
