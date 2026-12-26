package org.fuin.porelo.client;

import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** What a person does here for a task that runs on a host. */
@Command(
        name = "task",
        mixinStandardHelpOptions = true,
        subcommands = ClientCertifyCommand.class,
        description = "Certifies the key of a task on a host.")
class ClientTaskCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 2;
    }
}
