package org.fuin.porelo.gate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.fuin.porelo.core.process.OwnMemory;
import org.fuin.porelo.core.process.ProgramLog;
import org.jspecify.annotations.Nullable;

/**
 * The gate's push, without its transport: one push of a task at a time, from receive-pack to its
 * answer; what receive-pack wrote judged, a refused ref put back, the task's ref passed on to the
 * upstream, and the listener told of each commit taken. {@link GitHttpServer}'s handler only maps
 * an HTTP request to it and its answer to git's protocol.
 *
 * <p>Only what receive-pack carried out is judged, put back or passed on: a command it refused
 * moved nothing. Whatever the ref, a push brings commits alone: a tag under a task's ref could
 * never be cleared. What a ref held before is read from the mirror, never taken from the client,
 * and a push that is refused or fails has every ref put back to it, only while the ref still holds
 * what this push wrote, so a push that came after and was taken stays.
 */
final class GatePush {

    /** What a push answered. */
    sealed interface Answer permits Busy, Refused, Landed {}

    /**
     * Another push of the task held the gate for longer than a push waits; nothing ran.
     *
     * @param said Why, for the agent.
     */
    record Busy(String said) implements Answer {}

    /**
     * Written, then refused as no commit, by the judge or by the upstream, and put back.
     *
     * @param said Why, for the agent.
     */
    record Refused(String said) implements Answer {}

    /**
     * Taken: receive-pack's own answer, its status and progress, for the client.
     *
     * @param response What receive-pack wrote.
     */
    record Landed(byte[] response) implements Answer {

        /** Checks what the record holds. */
        Landed {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public boolean equals(final Object other) {
            return other instanceof Landed that && Arrays.equals(response, that.response);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(response);
        }

        @Override
        public String toString() {
            return "Landed[" + response.length + " bytes]";
        }
    }

    private final Path mirror;
    private final @Nullable String ref;
    private final GitHttpServer.GitProcess git;
    private final ReentrantLock pushing;
    private final Duration wait;
    private final GitHttpServer.@Nullable Arrivals arrivals;
    private final GitHttpServer.@Nullable Upstream upstream;
    private final GitHttpServer.@Nullable Taken taken;
    private final @Nullable OwnMemory memory;
    private final @Nullable String staging;

    /**
     * Constructor with what one push of a task needs.
     *
     * @param mirror The bare mirror.
     * @param ref The task's incoming ref, or {@code null} for an unscoped gate.
     * @param git Runs git.
     * @param pushing Held by one push of the task from receive-pack to its answer.
     * @param wait The longest a push waits for another of the same task.
     * @param arrivals Judges what a push brought, or {@code null} when nothing judges.
     * @param upstream Where the task's ref is passed on, or {@code null} for an offline task.
     * @param taken Told of each commit the task's ref took, or {@code null}.
     * @param memory Tells that a git was ended for memory, or {@code null} when nothing does.
     */
    GatePush(
            final Path mirror,
            final @Nullable String ref,
            final GitHttpServer.GitProcess git,
            final ReentrantLock pushing,
            final Duration wait,
            final GitHttpServer.@Nullable Arrivals arrivals,
            final GitHttpServer.@Nullable Upstream upstream,
            final GitHttpServer.@Nullable Taken taken,
            final @Nullable OwnMemory memory) {
        this.mirror = Objects.requireNonNull(mirror, "mirror");
        this.ref = ref;
        this.git = Objects.requireNonNull(git, "git");
        this.pushing = Objects.requireNonNull(pushing, "pushing");
        this.wait = Objects.requireNonNull(wait, "wait");
        this.arrivals = arrivals;
        this.upstream = upstream;
        this.taken = taken;
        this.memory = memory;
        // Only a push that is judged waits on a ref of its own: nothing else decides on it.
        this.staging =
                arrivals != null && ref != null && ref.startsWith(GitGate.INCOMING)
                        ? GitGate.ARRIVING + ref.substring(GitGate.INCOMING.length())
                        : null;
    }

    /**
     * Runs one push.
     *
     * @param receivePack The arguments after {@code git} that run receive-pack on the mirror.
     * @param body The request body, spooled.
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @param reported The refs receive-pack's answer reports {@code ok}, or {@code null} when the
     *     client asked for no report.
     * @return What it answered.
     * @throws IOException If git fails, or the wait is interrupted.
     */
    Answer push(
            final List<String> receivePack,
            final Path body,
            final List<String[]> commands,
            final Function<byte[], @Nullable Set<String>> reported)
            throws IOException {
        // One push at a time, from receive-pack to its answer: a second push that moved the ref
        // while the first was judged left the first's refusal nothing to put back, and was itself
        // judged only from the first's commit.
        final boolean held;
        try {
            held = pushing.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for another push", ex);
        }
        if (!held) {
            return new Busy(
                    "another push of this task was judged or passed on for longer than "
                            + wait.toSeconds()
                            + " seconds; nothing was taken - push again");
        }
        try {
            final String arriving = staging;
            final List<String> receiving =
                    arriving == null ? receivePack : staged(receivePack, body, arriving);
            try {
                final Map<String, String> before = tips(commands);
                final OwnMemory.@Nullable Counts counts = counts();
                final byte[] answered;
                final List<String[]> written;
                final String refused;
                try {
                    // What receive-pack answers is its status and progress, kilobytes: held, so a
                    // refusal can replace it.
                    final ByteArrayOutputStream response = new ByteArrayOutputStream();
                    final boolean killed = git.streamKilled(receiving, body, response);
                    answered =
                            arriving == null
                                    ? response.toByteArray()
                                    : renamed(
                                            response.toByteArray(),
                                            arriving,
                                            Objects.requireNonNull(ref, "a staged push has a ref"));
                    written = written(commands, before);
                    // Killed while it took the push in or while it checked it: its answer invites
                    // the agent to push the same again.
                    final String ended =
                            killed && !carriedOut(commands) ? endedForMemory(counts) : null;
                    refused = ended == null ? refusal(written) : ended;
                } catch (IOException | RuntimeException | Error ex) {
                    // Nobody decided on what receive-pack may have written.
                    try {
                        putBack(commands, before);
                    } catch (IOException | RuntimeException again) {
                        ex.addSuppressed(again);
                        throw ex;
                    }
                    final String ended = endedForMemory(counts, ex);
                    if (ended != null) {
                        return new Refused(ended);
                    }
                    throw ex;
                }
                if (refused != null) {
                    putBack(commands, before);
                    return new Refused(refused);
                }
                tellTaken(written, reported.apply(answered));
                return new Landed(answered);
            } finally {
                if (arriving != null) {
                    drop(arriving);
                }
            }
        } finally {
            pushing.unlock();
        }
    }

    /**
     * Asks everybody who may refuse what a push wrote, and moves the task's ref when nobody does.
     *
     * @param written What receive-pack carried out.
     * @return {@code null} when it is taken, else why not, for the agent.
     */
    private @Nullable String refusal(final List<String[]> written) throws IOException {
        String said = notACommit(written);
        if (said == null) {
            said = judge(written);
        }
        if (said == null && upstream != null) {
            said = passOn(upstream, written);
        }
        if (said == null && staging != null) {
            said = arrive(written);
        }
        return said;
    }

    /**
     * Has receive-pack write the task's push to its staging ref rather than to the task's ref: the
     * staging ref is set to what the task's ref holds, so receive-pack checks the push's old side
     * against it, and the push's commands are renamed in the spooled request, in place, since both
     * names are as long. What an ended gate left there is thereby gone.
     *
     * @return receive-pack's arguments, with the staging ref shown to it alone.
     */
    private List<String> staged(
            final List<String> receivePack, final Path body, final String arriving)
            throws IOException {
        final String task = Objects.requireNonNull(ref, "a staged push has a ref");
        final String held = tipOf(task);
        if (GitHttpServer.ZERO.equals(held)) {
            drop(arriving);
        } else {
            git.runOrFail(
                    List.of("--git-dir", mirror.toString(), "update-ref", arriving, held),
                    new byte[0]);
        }
        final byte[] name = arriving.getBytes(StandardCharsets.UTF_8);
        try (java.nio.channels.FileChannel request =
                java.nio.channels.FileChannel.open(body, java.nio.file.StandardOpenOption.WRITE)) {
            for (final int offset : PktLine.nameOffsets(RequestBodySpool.head(body), task)) {
                request.write(java.nio.ByteBuffer.wrap(name), offset);
            }
        }
        // Every staging ref is hidden; a later entry shows this one to receive-pack, which refuses
        // to update a hidden ref.
        final List<String> receiving = new ArrayList<>(receivePack);
        receiving.addAll(
                receiving.indexOf("receive-pack"), List.of("-c", "receive.hideRefs=!" + arriving));
        return receiving;
    }

    /** Returns the ref receive-pack wrote a command to: the staging ref for the task's own. */
    private String where(final String[] command) {
        final String arriving = staging;
        return arriving != null && command[2].equals(ref) ? arriving : command[2];
    }

    /**
     * Moves the task's ref to what its judge took, from what it held before: only now has the push
     * arrived.
     *
     * @param commands The push's commands receive-pack carried out.
     * @return {@code null} when it moved, else why not, for the agent.
     */
    private @Nullable String arrive(final List<String[]> commands) {
        for (final String[] command : commands) {
            if (!command[2].equals(ref)) {
                continue;
            }
            final List<String> move =
                    GitHttpServer.ZERO.equals(command[1])
                            ? List.of(
                                    "--git-dir",
                                    mirror.toString(),
                                    "update-ref",
                                    "-d",
                                    command[2],
                                    command[0])
                            : List.of(
                                    "--git-dir",
                                    mirror.toString(),
                                    "update-ref",
                                    command[2],
                                    command[1],
                                    command[0]);
            final OwnMemory.@Nullable Counts counts = counts();
            try {
                // git's exit says whether the ref still held what was judged from.
                git.runOrFail(move, new byte[0]);
            } catch (IOException ex) {
                ProgramLog.failed(
                        "could not move "
                                + GitHttpServer.printable(command[2])
                                + ": "
                                + GitHttpServer.printable(String.valueOf(ex.getMessage())),
                        "a gate could not move a task's ref",
                        ex);
                final String ended = endedForMemory(counts, ex);
                return ended == null
                        ? "the task's ref moved while this push was judged; nothing was taken -"
                                + " push again"
                        : ended;
            }
        }
        return null;
    }

    /** Whether every ref a push names holds what the push gives it. */
    private boolean carriedOut(final List<String[]> commands) throws IOException {
        final Map<String, String> now = tips(commands);
        return commands.stream().allMatch(each -> each[1].equals(now.get(each[2])));
    }

    private OwnMemory.@Nullable Counts counts() {
        return memory == null ? null : memory.now();
    }

    /**
     * Says that a git was ended for memory, when what failed is a git that was killed: the counts
     * are those of the whole gate, and a fetch beside this push may have been what ended.
     */
    private @Nullable String endedForMemory(
            final OwnMemory.@Nullable Counts before, final Throwable failure) {
        return GitSubprocess.killed(failure) ? endedForMemory(before) : null;
    }

    /**
     * Says to the agent that a git of this push, known to be killed since the counts were read, was
     * ended for memory; without it the agent sends the same push again and again.
     */
    private @Nullable String endedForMemory(final OwnMemory.@Nullable Counts before) {
        final String reason = memory == null || before == null ? null : memory.reason(before);
        if (reason == null) {
            return null;
        }
        ProgramLog.line(
                "refused: a git of this gate was ended: " + reason,
                "a gate's git was ended for memory");
        return "the gate's git was ended while it worked on this push: "
                + reason
                + "; nothing was taken";
    }

    /** Deletes the staging ref, whatever it holds: nothing but a push reads it. */
    private void drop(final String arriving) throws IOException {
        if (!GitHttpServer.ZERO.equals(tipOf(arriving))) {
            git.runOrFail(
                    List.of("--git-dir", mirror.toString(), "update-ref", "-d", arriving),
                    new byte[0]);
        }
    }

    /**
     * Returns the object a ref holds in the mirror, or the zero id when it does not exist; a read
     * that fails throws, so it is never taken for a ref that is not there.
     */
    private String tipOf(final String name) throws IOException {
        final String listed =
                new String(
                        git.runOrFail(
                                List.of(
                                        "--git-dir",
                                        mirror.toString(),
                                        "for-each-ref",
                                        "--format=%(objectname) %(refname)",
                                        name),
                                new byte[0]),
                        StandardCharsets.UTF_8);
        // git lists what lies below the name too.
        return listed.lines()
                .filter(line -> line.endsWith(" " + name))
                .map(line -> line.substring(0, line.indexOf(' ')))
                .findFirst()
                .orElse(GitHttpServer.ZERO);
    }

    /** Puts the task's ref's name back where receive-pack's answer says the staging ref's. */
    private static byte[] renamed(final byte[] answer, final String from, final String to) {
        final byte[] wanted = from.getBytes(StandardCharsets.UTF_8);
        final byte[] put = to.getBytes(StandardCharsets.UTF_8);
        final byte[] out = answer.clone();
        for (int at = 0; at + wanted.length <= out.length; at++) {
            if (Arrays.equals(out, at, at + wanted.length, wanted, 0, wanted.length)) {
                System.arraycopy(put, 0, out, at, put.length);
                at += wanted.length - 1;
            }
        }
        return out;
    }

    /**
     * Gives the upstream what a push wrote to the task's ref.
     *
     * @param to The upstream.
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @return {@code null} when the upstream took it, else why not, for the agent.
     */
    private @Nullable String passOn(final GitHttpServer.Upstream to, final List<String[]> commands)
            throws IOException {
        for (final String[] command : commands) {
            if (!command[2].equals(ref) && !to.keepsRescues()) {
                // The task's rescue stays on the host.
                continue;
            }
            final OwnMemory.@Nullable Counts counts = counts();
            final String said = to.passOn(command[2], command[1]);
            if (said == null) {
                continue;
            }
            ProgramLog.line(
                    "the upstream did not take "
                            + GitHttpServer.printable(command[2])
                            + ": "
                            + said,
                    "the upstream did not take a push");
            final String ended = GitRefusals.killed(said) ? endedForMemory(counts) : null;
            if (ended != null) {
                return ended;
            }
            // As it comes: a forge that refused says so in it, and one that did not answer is not
            // said to have refused.
            return said.strip().replace('\n', ' ');
        }
        return null;
    }

    /** Returns what each ref a push names holds, by the name the push gives it. */
    private Map<String, String> tips(final List<String[]> commands) throws IOException {
        final Map<String, String> tips = new LinkedHashMap<>();
        for (final String[] command : commands) {
            if (!tips.containsKey(command[2])) {
                tips.put(command[2], tipOf(where(command)));
            }
        }
        return tips;
    }

    /**
     * Returns what receive-pack carried out, read from the mirror: it may refuse some or all of a
     * push, and says so only to the client. A ref it moved holds what a command names and did not
     * before; one the push names twice counts once, from what it held before to what it holds now.
     *
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @param before What each ref held before receive-pack ran.
     * @return The same form, each old side the one read before.
     */
    private List<String[]> written(final List<String[]> commands, final Map<String, String> before)
            throws IOException {
        final Map<String, String> now = tips(commands);
        final List<String[]> written = new ArrayList<>();
        before.forEach(
                (name, held) -> {
                    final String holds = now.getOrDefault(name, GitHttpServer.ZERO);
                    if (!holds.equals(held)
                            && commands.stream()
                                    .anyMatch(
                                            each ->
                                                    each[2].equals(name)
                                                            && each[1].equals(holds))) {
                        written.add(new String[] {held, holds, name});
                    }
                });
        return written;
    }

    /**
     * Refuses a push that brings anything but commits, to whichever ref.
     *
     * @param commands The push's commands receive-pack carried out.
     * @return {@code null} when each brings a commit or deletes its ref, else why not, for the
     *     agent.
     */
    private @Nullable String notACommit(final List<String[]> commands) throws IOException {
        for (final String[] command : commands) {
            if (GitHttpServer.ZERO.equals(command[1])) {
                continue;
            }
            String said;
            final OwnMemory.@Nullable Counts counts = counts();
            try {
                final String type = typeOf(command[1]);
                said =
                        "commit".equals(type)
                                ? null
                                : "the push brings a "
                                        + (type.isEmpty() ? "missing object" : type)
                                        + ", not a commit";
            } catch (IOException | RuntimeException | Error ex) {
                final String unjudged = notJudged(command, ex);
                final String ended = endedForMemory(counts, ex);
                said = ended == null ? unjudged : ended;
            }
            if (said == null) {
                continue;
            }
            logRefusal(command, said);
            return said;
        }
        return null;
    }

    /** Returns the type git names an object of the mirror with, or nothing when it has none. */
    private String typeOf(final String object) throws IOException {
        try {
            return new String(
                            git.runOrFail(
                                    List.of(
                                            "--git-dir",
                                            mirror.toString(),
                                            "cat-file",
                                            "-t",
                                            object),
                                    new byte[0]),
                            StandardCharsets.US_ASCII)
                    .strip();
        } catch (final GitSubprocess.Failed ex) {
            if (ex.killed()) {
                throw ex;
            }
            // How git says that it has no such object.
            return "";
        }
    }

    /** Logs why a push could not be judged, and returns what the agent is told. */
    private static String notJudged(final String[] command, final Throwable failure) {
        ProgramLog.failed(
                "could not judge "
                        + GitHttpServer.printable(command[1])
                        + ": "
                        + GitHttpServer.printable(String.valueOf(failure.getMessage())),
                "a gate could not judge a push",
                failure);
        return "commit " + command[1] + " could not be judged; push again";
    }

    private static void logRefusal(final String[] command, final String said) {
        ProgramLog.line(
                "refused "
                        + GitHttpServer.printable(command[2])
                        + ": "
                        + GitHttpServer.printable(said),
                "a gate refused a push");
    }

    /**
     * Judges what a push wrote to the task's ref.
     *
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @return {@code null} when every update is accepted or none is judged, else why not.
     */
    private @Nullable String judge(final List<String[]> commands) throws IOException {
        final GitHttpServer.Arrivals judge = arrivals;
        if (judge == null) {
            return null;
        }
        for (final String[] command : commands) {
            // The task's rescue is the person's, kept on the host and never passed
            // on; a deletion brings nothing to judge.
            if (!command[2].equals(ref) || GitHttpServer.ZERO.equals(command[1])) {
                continue;
            }
            String said;
            final OwnMemory.@Nullable Counts counts = counts();
            try {
                said = judge.judge(command[0], command[1]);
            } catch (IOException | RuntimeException | Error ex) {
                // Not judged is not taken, whatever failed: the ref goes back as for a refusal.
                final String unjudged = notJudged(command, ex);
                final String ended = endedForMemory(counts, ex);
                said = ended == null ? unjudged : ended;
            }
            if (said == null) {
                continue;
            }
            logRefusal(command, said);
            return said;
        }
        return null;
    }

    /**
     * Tells the listener of each commit the task's ref took; what it throws is said in the log,
     * since the push itself landed.
     *
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @param ok The refs receive-pack reported {@code ok}, or {@code null} when the client asked
     *     for no report.
     */
    private void tellTaken(final List<String[]> commands, final @Nullable Set<String> ok) {
        final GitHttpServer.Taken listener = taken;
        if (listener == null) {
            return;
        }
        for (final String[] command : commands) {
            // The task's rescue is the person's; a deletion brings no commit.
            if (!command[2].equals(ref) || GitHttpServer.ZERO.equals(command[1])) {
                continue;
            }
            // receive-pack ends well when it refuses a ref too: only its report says it landed.
            if (ok != null && !ok.contains(command[2])) {
                continue;
            }
            try {
                listener.taken(command[1]);
            } catch (RuntimeException ex) {
                ProgramLog.failed(
                        "could not tell the task of "
                                + GitHttpServer.printable(command[1])
                                + ": "
                                + GitHttpServer.printable(String.valueOf(ex.getMessage())),
                        "a gate could not tell a task of its push",
                        ex);
            }
        }
    }

    /**
     * Puts every ref a push names back to what it held before, each only while it still holds what
     * this push wrote: a push that came after and was taken stays, and so does a ref this push
     * never moved. One that cannot be put back keeps no other from it.
     *
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @param before What each ref held before receive-pack ran.
     * @throws IOException If one could not be put back, once each was tried.
     */
    private void putBack(final List<String[]> commands, final Map<String, String> before)
            throws IOException {
        IOException failed = null;
        for (final String[] command : commands) {
            final String held =
                    Objects.requireNonNull(before.get(command[2]), "each ref was read before");
            // The task's staged ref never moved: what the push wrote waits on the staging ref
            // alone.
            if (held.equals(command[1]) || !where(command).equals(command[2])) {
                continue;
            }
            final List<String> back =
                    new ArrayList<>(List.of("--git-dir", mirror.toString(), "update-ref"));
            back.addAll(
                    GitHttpServer.ZERO.equals(held)
                            ? List.of("-d", command[2], command[1])
                            : List.of(command[2], held, command[1]));
            try {
                git.run(back, new byte[0]);
            } catch (IOException ex) {
                if (failed == null) {
                    failed = ex;
                } else {
                    failed.addSuppressed(ex);
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
    }
}
