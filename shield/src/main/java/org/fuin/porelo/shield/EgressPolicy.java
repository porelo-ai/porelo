package org.fuin.porelo.shield;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;

/**
 * Changes a running container's egress policy without restarting it: the part of {@link
 * NftEgressEnforcement} that edits the live sets, and used by nothing else.
 *
 * <p>An allow decision has to take effect on the agent's next attempt, so the address is added to
 * the live nftables set rather than by regenerating and reloading the ruleset. Reloading would drop
 * conntrack state and kill every connection the agent already had open.
 *
 * <p>Only ever adds to the allow sets. There is no method here that opens the chain policy, and
 * there should not be: everything this class can do widens access by exactly one address.
 */
final class EgressPolicy {

    /** What nft says about an element that is not in the set. */
    private static final String NOT_THERE = "No such file or directory";

    /** What nft says about an element that is already in the set. */
    private static final String ALREADY_THERE = "File exists";

    private final CommandRunner runner;

    private final Function<List<String>, List<String>> entering;

    private final Function<String, Path> programs;

    /**
     * Constructor.
     *
     * @param runner Runs external programs.
     * @param entering Wraps a command so it runs in the run's network, asked right before; it
     *     throws when the run ended or cannot be confirmed.
     * @param programs Finds the programs by their fixed paths.
     */
    EgressPolicy(
            CommandRunner runner,
            Function<List<String>, List<String>> entering,
            Function<String, Path> programs) {
        this.programs = programs;
        this.runner = runner;
        this.entering = entering;
    }

    /**
     * Adds one address to the allow set.
     *
     * <p>An address that is already in the set is the outcome asked for, not a failure. {@code nft}
     * disagrees - it answers {@code File exists} - and a watcher restarted against a container that
     * kept running re-applies every decision it recorded, which would otherwise report each one as
     * an allow that did not take effect.
     *
     * @param destination One address, parsed when it was made.
     */
    void allow(Destination destination) {
        final String address = destination.address();
        final String set = destination.v6() ? "allowed_v6" : "allowed_v4";
        final CommandResult result =
                runner.run(
                        Command.of(
                                nsenter(
                                        "nft",
                                        "add",
                                        "element",
                                        "inet",
                                        "porelo",
                                        set,
                                        "{ " + address + " }")));
        if (!result.successful() && !result.standardError().contains(ALREADY_THERE)) {
            result.orFail();
        }
    }

    /**
     * Takes one address back out of the allow set.
     *
     * <p><strong>This stops new connections and not the one already running.</strong> The ruleset
     * accepts {@code ct state established,related} without consulting the set again, so a transfer
     * in progress runs to its end. That is deliberate - severing a live connection reaches an agent
     * as a network fault it cannot distinguish from a broken link - and it is why anything
     * reporting a withdrawal has to say so rather than claiming the host is now unreachable.
     *
     * <p>An address that is not in the set is the outcome asked for, not a failure: two withdrawals
     * of the same name, or a name whose address was never reached, both arrive here.
     *
     * @param destination One address, parsed when it was made.
     */
    void withdraw(Destination destination) {
        final String address = destination.address();
        final String set = destination.v6() ? "allowed_v6" : "allowed_v4";
        final CommandResult result =
                runner.run(
                        Command.of(
                                nsenter(
                                        "nft",
                                        "delete",
                                        "element",
                                        "inet",
                                        "porelo",
                                        set,
                                        "{ " + address + " }")));
        if (!result.successful() && !result.standardError().contains(NOT_THERE)) {
            result.orFail();
        }
    }

    /**
     * Returns the addresses currently allowed.
     *
     * @param set Set name, {@code allowed_v4} or {@code allowed_v6}.
     * @return Raw output of {@code nft list set}.
     */
    String list(String set) {
        return runner.runOrFail(Command.of(nsenter("nft", "list", "set", "inet", "porelo", set)))
                .standardOutput();
    }

    private List<String> nsenter(String... command) {
        final List<String> resolved = new ArrayList<>(List.of(command));
        resolved.set(0, programs.apply(command[0]).toString());
        return entering.apply(resolved);
    }
}
