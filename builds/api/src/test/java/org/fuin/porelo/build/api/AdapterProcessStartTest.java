package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.ProcessGroup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What guards each start of an adapter, and how what it started ends with it. */
class AdapterProcessStartTest {

    private static final String OPEN = "the adapter can be changed by others";

    @TempDir private Path directory;

    private Path adapter;

    @BeforeEach
    void write() throws IOException {
        adapter = Launcher.write(directory.resolve("adapter"), Map.of(), Parent.class);
    }

    private AdapterProcess started(final AdapterProcess.Guard guard) {
        return new AdapterProcess(
                adapter,
                directory.resolve("a.sock"),
                LimitFactors.DEFAULT,
                null,
                client -> {},
                guard);
    }

    // Harm: another account's program, put there between two starts, gets the tokens.
    @Test
    void anAdapterOthersCouldChangeSinceItsStartIsNotStartedAgain() throws Exception {
        final AtomicBoolean open = new AtomicBoolean();
        try (AdapterProcess process =
                started(new AdapterProcess.Guard(file -> open.get() ? OPEN : null, null))) {
            final ProcessHandle first = said("leader");
            first.destroyForcibly();
            first.onExit().get(10, TimeUnit.SECONDS);
            open.set(true);

            assertThatThrownBy(() -> process.first().asked(null, client -> "answered"))
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessage(OPEN);
        }
    }

    // Harm: a worker goes on with the token, or an id used again ends another program's group.
    @Test
    void theGroupEndsOnceWithItsLeaderAndNotAgainAtTheClose() throws Exception {
        final List<Long> ended = new CopyOnWriteArrayList<>();
        final ProcessHandle leader;
        final ProcessHandle worker;
        try (AdapterProcess process =
                started(
                        new AdapterProcess.Guard(
                                file -> null,
                                group -> {
                                    ended.add(group);
                                    ProcessGroup.end(group);
                                }))) {
            leader = said("leader");
            worker = said("worker");
            assertThat(process.first().<String>asked(null, client -> "answered"))
                    .isEqualTo("answered");
            assertThat(ended).as("while the adapter runs").isEmpty();

            leader.destroyForcibly();
            worker.onExit().get(10, TimeUnit.SECONDS);
            assertThat(ended).as("ended with its leader").containsExactly(leader.pid());
        }
        assertThat(ended).as("not again at the close").containsExactly(leader.pid());
    }

    private ProcessHandle said(final String name) throws IOException {
        return ProcessHandle.of(Long.parseLong(Files.readString(directory.resolve(name))))
                .orElseThrow();
    }

    /** An adapter that starts a worker and leaves both ids beside its socket. */
    public static final class Parent {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         * @throws IOException When the worker does not start or the socket cannot be created.
         */
        public static void main(final String[] arguments) throws IOException {
            final Path socket = Path.of(arguments[arguments.length - 1]);
            final Process worker =
                    new ProcessBuilder("sleep", "30")
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
            Files.writeString(socket.resolveSibling("worker"), Long.toString(worker.pid()));
            Files.writeString(
                    socket.resolveSibling("leader"), Long.toString(ProcessHandle.current().pid()));
            try (HttpServer server = HttpServer.bind(HttpServer.Settings.of(socket, List.of()))) {
                System.out.println("ready " + socket);
                System.out.flush();
                server.run();
            }
        }
    }
}
