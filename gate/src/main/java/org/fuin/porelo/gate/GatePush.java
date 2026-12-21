package org.fuin.porelo.gate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * The gate's push, without its transport: one push of a task at a time, from receive-pack to its
 * answer; what receive-pack wrote judged, a refused ref put back, the task's ref passed on to the
 * upstream, and the listener told of each commit taken. {@link GitHttpServer}'s handler only maps
 * an HTTP request to it and its answer to git's protocol.
 *
 * <p>Only what receive-pack carried out is judged, put back or passed on: a command it refused
 * moved nothing. A ref is put back only while it still holds what this push wrote, so a push that
 * came after and was taken stays.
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
     * Written, then refused by the judge or the upstream and put back.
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
     */
    GatePush(
            final Path mirror,
            final @Nullable String ref,
            final GitHttpServer.GitProcess git,
            final ReentrantLock pushing,
            final Duration wait,
            final GitHttpServer.@Nullable Arrivals arrivals,
            final GitHttpServer.@Nullable Upstream upstream,
            final GitHttpServer.@Nullable Taken taken) {
        this.mirror = Objects.requireNonNull(mirror, "mirror");
        this.ref = ref;
        this.git = Objects.requireNonNull(git, "git");
        this.pushing = Objects.requireNonNull(pushing, "pushing");
        this.wait = Objects.requireNonNull(wait, "wait");
        this.arrivals = arrivals;
        this.upstream = upstream;
        this.taken = taken;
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
                // What receive-pack answers is its status and progress, kilobytes: held, so a
                // refusal can replace it.
                final ByteArrayOutputStream response = new ByteArrayOutputStream();
                git.stream(receiving, body, response);
                final byte[] answered =
                        arriving == null
                                ? response.toByteArray()
                                : renamed(
                                        response.toByteArray(),
                                        arriving,
                                        Objects.requireNonNull(ref, "a staged push has a ref"));

                // Only what receive-pack wrote: a command it refused moved nothing, and is
                // neither judged, put back nor passed on.
                final List<String[]> written = written(commands);
                final String judged = judge(written);
                if (judged != null) {
                    return new Refused(judged);
                }
                if (upstream != null) {
                    final String passed = passOn(upstream, written);
                    if (passed != null) {
                        return new Refused(passed);
                    }
                }
                if (arriving != null) {
                    final String moved = arrive(written);
                    if (moved != null) {
                        return new Refused(moved);
                    }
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
            try {
                // git's exit says whether the ref still held what was judged from.
                git.runOrFail(move, new byte[0]);
            } catch (IOException ex) {
                System.err.println(
                        "could not move "
                                + GitHttpServer.printable(command[2])
                                + ": "
                                + GitHttpServer.printable(String.valueOf(ex.getMessage())));
                return "the task's ref moved while this push was judged; nothing was taken - push"
                        + " again";
            }
        }
        return null;
    }

    /** Deletes the staging ref, whatever it holds: nothing but a push reads it. */
    private void drop(final String arriving) throws IOException {
        if (!GitHttpServer.ZERO.equals(tipOf(arriving))) {
            git.runOrFail(
                    List.of("--git-dir", mirror.toString(), "update-ref", "-d", arriving),
                    new byte[0]);
        }
    }

    /** Returns the commit a ref holds in the mirror, or the zero id when it does not exist. */
    private String tipOf(final String name) throws IOException {
        final String now =
                new String(
                                git.run(
                                        List.of(
                                                "--git-dir",
                                                mirror.toString(),
                                                "for-each-ref",
                                                "--format=%(objectname)",
                                                name),
                                        new byte[0]),
                                StandardCharsets.US_ASCII)
                        .strip();
        return now.isEmpty() ? GitHttpServer.ZERO : now;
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
     * Gives the upstream what a push wrote to the task's ref, and puts the mirror's ref back when
     * it is refused.
     *
     * @param to The upstream.
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @return {@code null} when the upstream took it, else why not, for the agent.
     */
    private @Nullable String passOn(final GitHttpServer.Upstream to, final List<String[]> commands)
            throws IOException {
        for (final String[] command : commands) {
            if (!command[2].equals(ref)) {
                // The rescue beside the task's ref stays on the host.
                continue;
            }
            final String said = to.passOn(command[2], command[1]);
            if (said == null) {
                continue;
            }
            System.err.println(
                    "the upstream did not take "
                            + GitHttpServer.printable(command[2])
                            + ": "
                            + said);
            putBack(command);
            // As it comes: a forge that refused says so in it, and one that did not answer is not
            // said to have refused.
            return said.strip().replace('\n', ' ');
        }
        return null;
    }

    /**
     * Returns the commands whose ref now stands where the command set it, read from the mirror:
     * receive-pack may refuse some or all of a push, and says so only to the client.
     *
     * @param commands The push's {@code <old> <new> <ref>} commands.
     * @return Those receive-pack carried out.
     */
    private List<String[]> written(final List<String[]> commands) throws IOException {
        if (arrivals == null && upstream == null) {
            // Nothing judges or passes on, so nothing needs the mirror read.
            return commands;
        }
        final List<String[]> written = new ArrayList<>();
        for (final String[] command : commands) {
            final String now =
                    new String(
                                    git.run(
                                            List.of(
                                                    "--git-dir",
                                                    mirror.toString(),
                                                    "show-ref",
                                                    "--hash",
                                                    "--verify",
                                                    where(command)),
                                            new byte[0]),
                                    StandardCharsets.US_ASCII)
                            .strip();
            if (GitHttpServer.ZERO.equals(command[1]) ? now.isEmpty() : now.equals(command[1])) {
                written.add(command);
            }
        }
        return written;
    }

    /**
     * Judges what a push wrote to the task's ref, and puts the mirror's ref back when it is
     * refused.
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
            // The rescue beside the task's ref is the person's, kept on the host and never passed
            // on; a deletion brings nothing to judge.
            if (!command[2].equals(ref) || GitHttpServer.ZERO.equals(command[1])) {
                continue;
            }
            String said;
            try {
                said = judge.judge(command[0], command[1]);
            } catch (IOException | RuntimeException | Error ex) {
                // Not judged is not taken, whatever failed: the ref goes back as for a refusal.
                System.err.println(
                        "could not judge "
                                + GitHttpServer.printable(command[1])
                                + ": "
                                + GitHttpServer.printable(String.valueOf(ex.getMessage())));
                said = "commit " + command[1] + " could not be judged; push again";
            }
            if (said == null) {
                continue;
            }
            System.err.println(
                    "refused "
                            + GitHttpServer.printable(command[2])
                            + ": "
                            + GitHttpServer.printable(said));
            putBack(command);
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
            // The rescue beside the task's ref is the person's; a deletion brings no commit.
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
                System.err.println(
                        "could not tell the task of "
                                + GitHttpServer.printable(command[1])
                                + ": "
                                + GitHttpServer.printable(String.valueOf(ex.getMessage())));
            }
        }
    }

    /**
     * Puts the mirror's ref back to where a push found it, only while it still holds what this push
     * wrote: a push that came after and was taken stays, and one waiting on a slow forge must not
     * set it back once it ends.
     */
    private void putBack(final String[] command) throws IOException {
        final String arriving = staging;
        if (arriving != null && command[2].equals(ref)) {
            // The task's ref never moved: what the push wrote waits on the staging ref alone.
            drop(arriving);
            return;
        }
        final List<String> back =
                GitHttpServer.ZERO.equals(command[0])
                        ? List.of(
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                "-d",
                                command[2],
                                command[1])
                        : List.of(
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                command[2],
                                command[0],
                                command[1]);
        git.run(back, new byte[0]);
    }
}
