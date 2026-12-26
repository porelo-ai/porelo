package org.fuin.porelo.app.model;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.LimitFactors;

/** Fetches a review head into a store owned by the reader, never the gate's mirror. */
final class HostReviewHeads {
    private static final String REF = "refs/porelo/review";

    @FunctionalInterface
    interface Starter {
        Process start(ProcessBuilder builder) throws IOException;
    }

    private HostReviewHeads() {}

    /**
     * Returns how long each git command of a fetch may take.
     *
     * @param limits The factors.
     * @return Twenty seconds under {@code machines}: a local git run against the loopback copy.
     */
    static Duration bound(LimitFactors limits) {
        return limits.machines(Duration.ofSeconds(20));
    }

    /** Runs under the store's lock, including the caller's subsequent maker read. */
    static void fetch(
            Path store,
            URI repository,
            String ref,
            String head,
            ForgeToken token,
            LimitFactors limits,
            Lending lending)
            throws IOException {
        fetch(store, repository, ref, head, token, limits, lending, ProcessBuilder::start);
    }

    /**
     * Fetches the head from this host's own forge alone, held until the last process ended.
     *
     * @param ref The ref the forge keeps the pull request's head at, as its adapter names it.
     * @throws LendingRefused When the repository lies elsewhere, or the forge is not held; no
     *     process is started.
     */
    static void fetch(
            Path store,
            URI repository,
            String ref,
            String head,
            ForgeToken token,
            LimitFactors limits,
            Lending lending,
            Starter starter)
            throws IOException {
        if (!ReviewAddress.isLoopback(repository.toString())) {
            throw new LendingRefused(
                    "a review head is fetched only from this host's own forge at"
                            + " http://127.0.0.1:<port>",
                    77);
        }
        try (Lending.Held held = lending.hold(repository.toString())) {
            fetchHeld(store, repository, ref, head, token, limits, starter);
        }
    }

    private static void fetchHeld(
            Path store,
            URI repository,
            String ref,
            String head,
            ForgeToken token,
            LimitFactors limits,
            Starter starter)
            throws IOException {
        final Duration bound = bound(limits);
        final String address = repository.toString();
        final String format = head.length() == 64 ? "sha256" : "sha1";
        if (Files.exists(store, LinkOption.NOFOLLOW_LINKS)
                && !format.equals(formatOf(store, bound, starter))) {
            // A store made for the other hash, or broken, would refuse every later fetch.
            remove(store);
        }
        org.fuin.porelo.wire.Directories.create(store);
        run(
                starter,
                store,
                bound,
                Map.of(),
                "init",
                "--bare",
                "--template=",
                "--object-format=" + format);
        // Scoped to this host's forge, just as HostForgeAccess lends it. Nothing is saved in git's
        // configuration, inherited from the daemon, or printed by a failed process.
        final Map<String, String> authorization =
                Map.of(
                        "GIT_CONFIG_COUNT", "2",
                        "GIT_CONFIG_KEY_0",
                                "http.http://127.0.0.1:" + repository.getPort() + "/.extraHeader",
                        "GIT_CONFIG_VALUE_0", token.header(),
                        "GIT_CONFIG_KEY_1", "http.followRedirects",
                        "GIT_CONFIG_VALUE_1", "false");
        run(
                starter,
                store,
                bound,
                authorization,
                "fetch",
                "--quiet",
                "--no-tags",
                "--no-write-fetch-head",
                "--no-recurse-submodules",
                "--no-auto-maintenance",
                "--depth=1",
                "--",
                address,
                "+" + ref + ":" + REF);
        if (!run(starter, store, bound, Map.of(), "rev-parse", "--verify", REF + "^{commit}")
                .strip()
                .equals(head)) {
            throw new IOException("the fetched review ref differs from its row");
        }
    }

    private static @org.jspecify.annotations.Nullable String formatOf(
            Path store, Duration bound, Starter starter) {
        try {
            return run(starter, store, bound, Map.of(), "rev-parse", "--show-object-format")
                    .strip();
        } catch (IOException ex) {
            return null;
        }
    }

    private static void remove(Path store) throws IOException {
        try (var walk = Files.walk(store)) {
            for (final Path each : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(each);
            }
        }
    }

    private static String run(
            Starter starter,
            Path store,
            Duration bound,
            Map<String, String> variables,
            String... arguments)
            throws IOException {
        // Keep a shallow fetch in a pack without imposing a file-size limit on real projects.
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--no-replace-objects",
                                "--git-dir=" + store,
                                "-c",
                                "core.hooksPath=/dev/null",
                                "-c",
                                "core.fsmonitor=false",
                                "-c",
                                "credential.helper=",
                                "-c",
                                "http.proxy=",
                                "-c",
                                "http.followRedirects=false",
                                "-c",
                                // Git reads 0 as unset and unpacks up to 100 loose objects.
                                "fetch.unpackLimit=1",
                                "-c",
                                "transfer.unpackLimit=1",
                                "-c",
                                "gc.auto=0"));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder = new ProcessBuilder(BoundedPrograms.held(command));
        builder.environment().clear();
        builder.environment()
                .putAll(
                        Map.of(
                                "PATH",
                                System.getenv().getOrDefault("PATH", "/usr/bin:/bin"),
                                "LC_ALL",
                                "C",
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null",
                                "GIT_CONFIG_NOSYSTEM",
                                "1",
                                "GIT_CONFIG_COUNT",
                                "0",
                                "GIT_TERMINAL_PROMPT",
                                "0",
                                "GIT_ALLOW_PROTOCOL",
                                "http"));
        builder.environment().putAll(variables);
        final Process process = starter.start(builder);
        final BoundedPrograms.Said said = BoundedPrograms.reading(process);
        process.getOutputStream().close();
        try (var readers = Executors.newVirtualThreadPerTaskExecutor()) {
            final long deadline = System.nanoTime() + bound.toNanos();
            try {
                final var output = readers.submit(() -> process.getInputStream().readNBytes(1025));
                final byte[] bytes = output.get(bound.toNanos(), TimeUnit.NANOSECONDS);
                if (bytes.length > 1024
                        || !process.waitFor(
                                Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                    throw new IOException("the bounded review fetch failed");
                if (process.exitValue() != 0) {
                    if (said.outOfMemory()) throw new OutOfMemory("fetches the review");
                    throw new IOException("the bounded review fetch failed");
                }
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("the review fetch was interrupted");
            } catch (ExecutionException | TimeoutException ex) {
                throw new IOException("the review fetch did not answer within its bound");
            } finally {
                process.descendants().forEach(child -> child.destroyForcibly());
                process.destroyForcibly();
                process.getInputStream().close();
            }
        }
    }

    /** A git on a review's head ended for want of memory, which its bound refused it. */
    static final class OutOfMemory extends IOException {

        private static final long serialVersionUID = 1L;

        /** Names what the git did. */
        OutOfMemory(final String what) {
            super("the git that " + what + " " + BoundedCommand.reached(BoundedPrograms.git()));
        }
    }
}
