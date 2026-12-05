package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.fuin.porelo.gate.GitGate.Landed;
import org.jspecify.annotations.Nullable;

/** Records where a task landed its work, and forgets it. */
final class LandedRefs {

    private final MirrorAccess access;

    private final Path mirror;

    private final @Nullable String upstreamUrl;

    private final Supplier<GitCredentials> lending;

    private final PendingReviewReader reader;

    LandedRefs(
            MirrorAccess access,
            @Nullable String upstreamUrl,
            Supplier<GitCredentials> lending,
            PendingReviewReader reader) {
        this.access = access;
        this.mirror = access.mirror();
        this.upstreamUrl = upstreamUrl;
        this.lending = lending;
        this.reader = reader;
    }

    /**
     * Returns the last commit this gate forwarded for a task to one branch of its upstream, as its
     * private record keeps it; reads only.
     */
    java.util.Optional<String> forwarded(String task, String branch) {
        final String ref = forwardedRef(task, branch);
        if (!reader.resolves(ref + "^{commit}")) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(
                access.gitIn("rev-parse", "--verify", ref + "^{commit}").standardOutput().strip());
    }

    String forwardedRef(String task, String branch) {
        // The same commit on another branch or upstream grants no permission to replace it there.
        final String destination =
                access.gitWithInput(
                                GitCredentials.Lease.EMPTY,
                                upstreamUrl + "\n" + branch,
                                "hash-object",
                                "--stdin")
                        .standardOutput()
                        .strip();
        return GitGate.FORWARDED + task + "/" + destination;
    }

    /**
     * Returns the first of {@code <branch>-2}, {@code -3}, ... the upstream does not hold, for a
     * person whose approve met earlier work: a suggestion, never a force over the branch that is
     * taken.
     */
    String nextFreeBranch(String taken) {
        final String upstream = upstreamUrl;
        if (upstream == null) {
            return taken + "-2";
        }
        try (GitCredentials.Lease lease = lending.get().forUrl(upstream)) {
            final String listed =
                    access.gitWith(lease, "ls-remote", "--heads", "--end-of-options", upstream)
                            .standardOutput();
            for (int next = 2; next < 100; next++) {
                final String candidate = taken + "-" + next;
                if (!listed.contains("refs/heads/" + candidate + "\n")
                        && !listed.endsWith("refs/heads/" + candidate)) {
                    return candidate;
                }
            }
        } catch (GateException ex) {
            return taken + "-2";
        }
        return taken + "-2";
    }

    /** Records that a task's work landed on a branch. */
    void recordLanded(String task, String branch, String commit) {
        // git checks the name: a task or branch that makes no ref name records nothing.
        access.gitIn("update-ref", GitGate.LANDED + task + "/" + branch, commit);
    }

    /** Says where a task's work landed. */
    List<Landed> landed(String task) {
        final String under = GitGate.LANDED + task + "/";
        return access.gitIn("for-each-ref", "--format=%(objectname) %(refname)", under)
                .standardOutput()
                .lines()
                .map(String::strip)
                .filter(line -> line.indexOf(' ') > 0)
                .map(
                        line ->
                                new Landed(
                                        line.substring(line.indexOf(' ') + 1 + under.length()),
                                        line.substring(0, line.indexOf(' '))))
                .toList();
    }

    /**
     * Says where a task's work landed by reading the mirror's files, with no git process: a fleet
     * view asks for every task twice a second.
     */
    static List<Landed> landedIn(Path mirror, String task) {
        if (!task.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || task.contains("..")) {
            return List.of();
        }
        final String under = GitGate.LANDED + task + "/";
        final Map<String, String> found = new TreeMap<>();
        try {
            final Path packed = mirror.resolve("packed-refs");
            if (Files.isRegularFile(packed)) {
                for (final String line : Files.readAllLines(packed, StandardCharsets.UTF_8)) {
                    final int space = line.indexOf(' ');
                    if (space == 40 && line.startsWith(under, space + 1)) {
                        found.put(
                                line.substring(space + 1 + under.length()), line.substring(0, 40));
                    }
                }
            }
            // A loose ref is newer than its packed line, so it wins.
            final Path loose = mirror.resolve(under);
            if (Files.isDirectory(loose)) {
                try (var files = Files.walk(loose)) {
                    for (final Path file : files.filter(Files::isRegularFile).toList()) {
                        final String commit =
                                Files.readString(file, StandardCharsets.UTF_8).strip();
                        if (commit.matches("[0-9a-f]{40}")) {
                            found.put(loose.relativize(file).toString().replace('\\', '/'), commit);
                        }
                    }
                }
            }
        } catch (IOException ex) {
            // A ref written while it was read: the next look sees it whole.
            return List.of();
        }
        return found.entrySet().stream()
                .map(entry -> new Landed(entry.getKey(), entry.getValue()))
                .toList();
    }

    /**
     * Forgets where an earlier task of this name landed its work, and nothing else of it: a new
     * task of the name has landed nothing, and its row and a reader naming it would otherwise take
     * the earlier task's work for its own. The task's own ref stays, which in a guarded project may
     * hold work nobody reviewed yet.
     */
    void forgetLanded(String name) {
        for (final Landed landed : landedIn(mirror, name)) {
            access.gitIn("update-ref", "-d", GitGate.LANDED + name + "/" + landed.branch());
        }
    }

    /**
     * Forgets the ref a task left at its gate: for an {@code online} task, whose push went on and
     * so waits for nobody, when it is removed or a new task of its name starts. Its rescue stays:
     * that work never went on, and waits. A new task of the same name otherwise met the old ref,
     * its plain push was refused with git's "fetch first", and an agent that followed the hint
     * pulled a removed task's work into its own.
     */
    void forget(String name) {
        if (reader.resolves(GitGate.INCOMING + name)) {
            access.gitIn("update-ref", "-d", GitGate.INCOMING + name);
        }
        forgetLanded(name);
        final Path pushed = mirror.resolve(GitGate.HOST_PUSHED);
        final Path record = pushed.resolve(name).normalize();
        if (!pushed.normalize().equals(record.getParent())) {
            // A name that is not one path segment names no record of a task.
            return;
        }
        try {
            Files.deleteIfExists(record);
            // Else a new task of the name asks the forge first and leases on the removed task's
            // branch, which it then replaces.
            Files.deleteIfExists(pushed.resolve("." + name + GitGate.HOST_PUSH_UNSETTLED));
        } catch (IOException ex) {
            throw new GateException(
                    "Could not forget what was last pushed for " + name + ": " + ex.getMessage(),
                    ex);
        }
    }
}
