package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.WaitingStart;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins that {@code Certify}, served by the certificates of a task, answers the waits {@code Start}
 * is handed on the same server: one set for both, made where the start is registered and handed to
 * the registered {@code Start} as the one shared.
 */
class CertifyWaitingStartTest {

    @TempDir Path dir;

    @Test
    void certifyOverTheDaemonAnswersAStartWaitingInItsServersWaits() throws Exception {
        final PoreloContext context = context();
        final Map<String, VarlinkServer.Method> methods = new HashMap<>();
        final VarlinkServer capturing =
                new VarlinkServer(dir.resolve("unused.sock"), PoreloDaemon.INTERFACE) {
                    @Override
                    public VarlinkServer method(
                            final String name, final Allowed allowed, final Method method) {
                        methods.put(name, method);
                        return this;
                    }
                };
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1));
        final TaskStartMethods.Shared started;
        try {
            started =
                    TaskMethods.register(
                            capturing,
                            context,
                            org.fuin.porelo.app.model.TaskInventory.deriving(context),
                            new org.fuin.porelo.app.task.TaskControl(context),
                            org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                            sweep);
        } finally {
            sweep.close();
        }
        // Waiting in the waits the server's Start was handed, as a start the person certifies.
        final CompletableFuture<String> asked = new CompletableFuture<>();
        final CompletableFuture<String> line = WaitingStart.waiting(started.certificates(), asked);
        final String start = asked.get(5, TimeUnit.SECONDS);
        final List<Map<String, Object>> sent = new ArrayList<>();

        TypedMethods.handler(methods.get("Certify"), TaskRequests.CERTIFY)
                .call(
                        Callers.PERSON,
                        TypedMethods.read(
                                TaskRequests.CERTIFY,
                                Map.of("start", start, "certificate", "the line")),
                        new VarlinkServer.Replies() {
                            @Override
                            public void more(final Map<String, Object> reply) {
                                sent.add(reply);
                            }

                            @Override
                            public void last(final Map<String, Object> reply) {
                                sent.add(reply);
                            }

                            @Override
                            public boolean streaming() {
                                return false;
                            }

                            @Override
                            public boolean open() {
                                return true;
                            }
                        });

        assertThat(sent).containsExactly(Map.of());
        assertThat(line.get(5, TimeUnit.SECONDS)).isEqualTo("the line");
    }

    @Test
    void theStartHandlerWaitsInTheWaitsItsRegistrationSharesWithCertify() throws Exception {
        final PoreloContext context = context();
        final Map<String, VarlinkServer.Method> methods = new HashMap<>();
        final VarlinkServer capturing =
                new VarlinkServer(dir.resolve("unused.sock"), PoreloDaemon.INTERFACE) {
                    @Override
                    public VarlinkServer method(
                            final String name, final Allowed allowed, final Method method) {
                        methods.put(name, method);
                        return this;
                    }
                };
        final CompletableFuture<String> asked = new CompletableFuture<>();
        final List<CompletableFuture<String>> lines = new ArrayList<>();
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1));
        final TaskStartMethods.Shared started;
        try {
            started =
                    TaskStartMethods.register(
                            capturing,
                            context,
                            org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                            ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                            sweep,
                            null,
                            // A start that waits in the waits the registered Start hands it.
                            (certificates, request, replies, caller) ->
                                    lines.add(WaitingStart.waiting(certificates, asked)));
        } finally {
            sweep.close();
        }

        TypedMethods.handler(methods.get("Start"), TaskRequests.START)
                .call(
                        Callers.PERSON,
                        org.fuin.porelo.app.task.StartRequest.from(Map.of()),
                        new VarlinkServer.Replies() {
                            @Override
                            public void more(final Map<String, Object> reply) {}

                            @Override
                            public void last(final Map<String, Object> reply) {}

                            @Override
                            public boolean streaming() {
                                return true;
                            }

                            @Override
                            public boolean open() {
                                return true;
                            }
                        });
        final String start = asked.get(5, TimeUnit.SECONDS);

        // Answered in the waits the registration shares, which Certify is handed.
        assertThat(
                        TaskCertificatesMethods.certified(
                                started.certificates(),
                                TypedMethods.read(
                                        TaskRequests.CERTIFY,
                                        Map.of("start", start, "certificate", "the line"))))
                .isEmpty();
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().get(5, TimeUnit.SECONDS)).isEqualTo("the line");
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
