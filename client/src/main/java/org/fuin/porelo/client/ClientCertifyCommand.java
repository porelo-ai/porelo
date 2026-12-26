package org.fuin.porelo.client;

import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.certify.HostCertifying;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Certifies the key of a task on a host anew; no task runs on this machine. */
@Command(
        name = "certify",
        mixinStandardHelpOptions = true,
        description = "Certifies a running task's key anew, for another week.")
class ClientCertifyCommand implements Callable<Integer>, AccountContext.Aware {

    @Parameters(index = "0", paramLabel = "TASK", description = "The task, by its own name.")
    private String task = "";

    @Option(
            names = "--host",
            required = true,
            paramLabel = "<login>@<host>",
            description = "The host the task runs on; certified here by your own agent.")
    private String host = "";

    @Option(
            names = {"-p", "--project"},
            paramLabel = "PROJECT",
            description = "The task's project, which the certificate names.")
    private @Nullable String project;

    @Spec private CommandSpec spec;

    private @Nullable AccountContext context;

    @Override
    public void setContext(final AccountContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        return HostCertifying.run(
                Objects.requireNonNull(context, "the factory sets the context"),
                host,
                project,
                task,
                spec.commandLine().getOut(),
                spec.commandLine().getErr());
    }
}
