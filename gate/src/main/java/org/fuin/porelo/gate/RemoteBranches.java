package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * The branches a repository's address answers git with, read without a mirror and without a forge's
 * API.
 *
 * <p>The address is one a client names, so git is told nothing of the account's configuration,
 * which could point it elsewhere, follows no redirect and may use the one protocol the address has.
 * What it answers is the remote's text: it is judged before anyone is shown it.
 */
public final class RemoteBranches {

    /** The most branches read; a longer answer is refused, never cut short. */
    public static final int MOST = 50_000;

    /** The longest branch name taken, as git's own limit on a reference leaves it. */
    private static final int LONGEST_NAME = 1024;

    /** Lines that are no branch, such as another namespace's references, read before giving up. */
    private static final int MOST_LINES = 2 * MOST;

    private static final String HEADS = "refs/heads/";

    private static final String SYMREF = "ref: ";

    /** Git without the account's and the system's configuration, asking nobody. */
    static final Map<String, String> UNATTENDED =
            Map.of(
                    "GIT_CONFIG_GLOBAL",
                    "/dev/null",
                    "GIT_CONFIG_SYSTEM",
                    "/dev/null",
                    "GIT_ASKPASS",
                    "/bin/false",
                    "SSH_ASKPASS_REQUIRE",
                    "never",
                    // What git says is sorted into causes by its English words.
                    "LC_ALL",
                    "C");

    private RemoteBranches() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** An answer that is not shown; its message says why in Porelo's own words. */
    public static final class NotShown extends GateException {

        private static final long serialVersionUID = 1L;

        NotShown(final String message) {
            super(message);
        }
    }

    /**
     * One branch.
     *
     * @param name Its name, without {@code refs/heads/}.
     * @param commit The commit it names, in full.
     */
    public record Branch(String name, String commit) {}

    /**
     * What git answered.
     *
     * @param result How git ended; its standard output is empty.
     * @param branches The branches, in git's order; empty when git failed or there is none.
     * @param head The branch {@code HEAD} names, or {@code null} when it names none that is there.
     */
    public record Answer(CommandResult result, List<Branch> branches, @Nullable String head) {

        /** Keeps a copy. */
        public Answer {
            branches = List.copyOf(branches);
        }
    }

    /**
     * Asks an address for its branches.
     *
     * @param runner Runs git.
     * @param lending What lends the credential for exactly this address.
     * @param address The address: https or ssh, never a path on this machine.
     * @param bounded Adds what keeps a connection from waiting without end.
     * @param limit How long git may take in all.
     * @return What it answered.
     * @throws SourceInputs.NotAllowed When the address is none git is told; nothing ran.
     * @throws NotShown When the answer has too many branches or one that cannot be shown.
     */
    public static Answer read(
            final CommandRunner runner,
            final GitCredentials lending,
            final String address,
            final UnaryOperator<Map<String, String>> bounded,
            final Duration limit) {
        final String judged = SourceInputs.address(address, false);
        final Lines lines = new Lines();
        final CommandResult result;
        try (GitCredentials.Lease lease = lending.forUrl(judged)) {
            final List<String> command = new ArrayList<>(List.of("git"));
            command.addAll(SourceInputs.OPTIONS);
            command.addAll(List.of("-c", "http.followRedirects=false", "-c", "credential.helper="));
            command.addAll(lease.arguments());
            command.addAll(
                    List.of(
                            "ls-remote",
                            "--symref",
                            "--end-of-options",
                            judged,
                            "HEAD",
                            HEADS + "*"));
            final Map<String, String> environment =
                    new LinkedHashMap<>(bounded.apply(lease.environment()));
            environment.putAll(UNATTENDED);
            environment.putAll(SourceInputs.environment(judged));
            // No repository lies at the root, so none's configuration is read.
            result =
                    runner.streamOutput(
                            Command.of(command)
                                    .in(Path.of("/"))
                                    .withEnvironment(environment)
                                    .withLimitInstead(limit),
                            lines::take);
        }
        return result.successful() ? lines.answer(result) : new Answer(result, List.of(), null);
    }

    /** The answer's lines as they come, so one without end is stopped where it is too long. */
    private static final class Lines {

        private final List<Branch> branches = new ArrayList<>();

        private int read;

        private @Nullable String head;

        private void take(final String line) {
            if (++read > MOST_LINES) {
                throw tooMany();
            }
            final int tab = line.indexOf('\t');
            if (tab < 0) {
                throw new NotShown("the repository answered a line that names no reference");
            }
            final String value = line.substring(0, tab);
            final String reference = line.substring(tab + 1);
            if (value.startsWith(SYMREF)) {
                if ("HEAD".equals(reference) && value.startsWith(SYMREF + HEADS)) {
                    head = value.substring((SYMREF + HEADS).length());
                }
                return;
            }
            if (!reference.startsWith(HEADS)) {
                return;
            }
            final String name = reference.substring(HEADS.length());
            if (branches.size() == MOST) {
                throw tooMany();
            }
            try {
                if (name.length() > LONGEST_NAME) {
                    throw unshowable();
                }
                SourceInputs.branch(name);
                branches.add(new Branch(name, SourceInputs.commit(value)));
            } catch (final SourceInputs.NotAllowed ex) {
                throw unshowable();
            }
        }

        private Answer answer(final CommandResult result) {
            final String named = head;
            final boolean there =
                    named != null && branches.stream().anyMatch(each -> each.name().equals(named));
            return new Answer(result, branches, there ? named : null);
        }

        private static NotShown tooMany() {
            return new NotShown("the repository has more than " + MOST + " branches");
        }

        private static NotShown unshowable() {
            return new NotShown(
                    "the repository has a branch whose name or commit cannot be shown safely");
        }
    }
}
