package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.shield.DnsPolicy;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Runs the container's own DNS resolver.
 *
 * <p>Without it, the agent uses whatever resolver the host uses and the firewall sees only
 * addresses, so a name the operator would have recognized arrives at the Allow prompt as an IP
 * nobody can place. With it, names resolve only where the project allows them.
 */
@Command(
        name = "dns",
        mixinStandardHelpOptions = true,
        description = "Runs the container's DNS resolver, answering only for allowed domains.")
public class ShieldDnsCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** Why no resolver starts over a runtime that tells no process of its tasks. */
    private static final String NO_PROCESSES =
            org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal("a resolver in a task");

    /** How long the resolver has to be started inside the task's network. */
    private static final java.time.Duration RESOLVER_PATIENCE = java.time.Duration.ofSeconds(20);

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            required = true,
            description = "Project name, as 'porelo project list' prints it.")
    private String projectName;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID,
            paramLabel = "<n>",
            required = true,
            description = "Host process id of the container's init process.")
    private long containerPid;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID_STARTED,
            paramLabel = "<instant>",
            required = true,
            description = "Start instant of the container's process, in ISO-8601 form.")
    private String pidStarted;

    /**
     * Builds the resolver's command in the run's network, asked right before; a test supplies its
     * resolver.
     */
    java.util.function.BiFunction<
                    org.fuin.porelo.shield.TaskEntry, String, java.util.Optional<List<String>>>
            resolver = (run, file) -> run.inNetwork(DnsPolicy.resolver(file));

    @Option(
            names = "--allow",
            paramLabel = "<domain>",
            split = ",",
            description = "Domains that may resolve. Everything else is NXDOMAIN.")
    private List<String> allowed = List.of();

    @Option(
            names = "--upstream",
            paramLabel = "<ip>",
            split = ",",
            description = "Resolvers to forward allowed queries to. Default: ${DEFAULT-VALUE}")
    private List<String> upstream = List.of("8.8.8.8");

    @Option(
            names = "--config-only",
            paramLabel = "<file>",
            description = "Writes the configuration and exits, without starting dnsmasq.")
    private @Nullable Path configOnly;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws IOException, InterruptedException {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (configOnly == null && context.processes().isEmpty()) {
            // Before its configuration is written: the resolver listens in the task's network
            // namespace, which such a runtime never gives.
            err.println("porelo: " + NO_PROCESSES);
            err.flush();
            return 69;
        }
        final Project project = GateSupport.byName(context, projectName);

        final DnsPolicy policy = new DnsPolicy(project.securityClass());
        allowed.forEach(policy::allow);
        upstream.forEach(policy::upstream);

        final Path config =
                configOnly != null ? configOnly : Files.createTempFile("porelo-dns-", ".conf");
        policy.writeTo(config);
        out.println("config    " + config);
        out.flush();

        if (configOnly != null) {
            return 0;
        }

        final Process dnsmasq;
        try {
            dnsmasq = startResolver(config);
        } catch (IOException ex) {
            // Its own file, written only for a resolver that now does not start.
            Files.deleteIfExists(config);
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        out.println(
                "resolver  "
                        + DnsPolicy.LISTEN_ADDRESS
                        + ":"
                        + DnsPolicy.PORT
                        + " in the namespace of pid "
                        + containerPid);
        out.flush();

        final int code = dnsmasq.waitFor();
        if (code != 0) {
            err.println("porelo: dnsmasq exited with " + code);
            err.flush();
        }
        return code == 0 ? 0 : 70;
    }

    Process startResolver(final Path config) throws IOException {
        final org.fuin.porelo.shield.TaskEntry run =
                org.fuin.porelo.shield.TaskEntry.given(
                        context.processes().orElseThrow(() -> new IOException(NO_PROCESSES)),
                        containerPid,
                        pidStarted);
        final List<String> command =
                resolver.apply(run, config.toString())
                        .orElseThrow(
                                () ->
                                        new IOException(
                                                "the container's process is no longer the task's;"
                                                        + " the resolver was not started"));
        final Process dnsmasq = new ProcessBuilder(command).inheritIO().start();
        // dnsmasq cannot hold itself until it is confirmed: asked again once nsenter started it,
        // the run that still goes on is the one whose process nsenter was given. One that ended
        // already holds nothing, and its exit is said by the caller.
        final boolean reached =
                org.fuin.porelo.shield.JoinGate.reached(
                        dnsmasq, command, RESOLVER_PATIENCE, context.limits());
        if (!reached) {
            // Ended at once, as when nsenter finds no dnsmasq, or something else runs: no
            // resolver runs in the task's network, and what was started is not left behind.
            final boolean ended =
                    org.fuin.porelo.wire.HelperPid.end(
                            dnsmasq.toHandle(),
                            context.limits().machines(org.fuin.porelo.wire.HelperPid.GRACE),
                            context.limits());
            throw new IOException(
                    "the resolver did not start in the task's network within "
                            + RESOLVER_PATIENCE.toSeconds()
                            + " s; "
                            + (ended
                                    ? "what was started was stopped"
                                    : "what was started did not end"));
        }
        if (run.ask() != org.fuin.porelo.runtime.container.RunAnswer.RUNS) {
            if (!org.fuin.porelo.wire.HelperPid.end(
                    dnsmasq.toHandle(),
                    context.limits().machines(org.fuin.porelo.wire.HelperPid.GRACE),
                    context.limits())) {
                throw new IOException(
                        "the container's process is no longer the task's, or could not be"
                                + " confirmed, once the resolver started, and the resolver could"
                                + " not be stopped");
            }
            throw new IOException(
                    "the container's process is no longer the task's, or could not be confirmed,"
                            + " once the resolver started; the resolver was stopped");
        }
        return dnsmasq;
    }
}
