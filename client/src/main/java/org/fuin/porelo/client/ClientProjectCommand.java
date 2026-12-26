package org.fuin.porelo.client;

import java.util.concurrent.Callable;
import org.fuin.porelo.app.organization.ProjectAddressCommand;
import org.fuin.porelo.app.organization.ProjectCreateRepositoryCommand;
import org.fuin.porelo.app.organization.ProjectListCommand;
import org.fuin.porelo.app.organization.ProjectMemberCommand;
import org.fuin.porelo.app.organization.ProjectOpenCommand;
import org.fuin.porelo.app.organization.ProjectRepositoryCommand;
import org.fuin.porelo.app.organization.ProjectReviewCommand;
import org.fuin.porelo.app.organization.ProjectShowCommand;
import org.fuin.porelo.app.organization.ProjectSignCommand;
import org.fuin.porelo.app.organization.ProjectSignRepositoryFileCommand;
import org.fuin.porelo.app.organization.ProjectVerifyCommand;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** The organization's project calls. */
@Command(
        name = "project",
        mixinStandardHelpOptions = true,
        subcommands = {
            ProjectListCommand.class,
            ProjectShowCommand.class,
            ProjectMemberCommand.class,
            ProjectAddressCommand.class,
            ProjectRepositoryCommand.class,
            ProjectSignCommand.class,
            ProjectSignRepositoryFileCommand.class,
            ProjectVerifyCommand.class,
            ProjectReviewCommand.class,
            ProjectCreateRepositoryCommand.class,
            ProjectOpenCommand.class
        },
        description = "Answers and changes the projects of the organization.")
class ClientProjectCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 2;
    }
}
