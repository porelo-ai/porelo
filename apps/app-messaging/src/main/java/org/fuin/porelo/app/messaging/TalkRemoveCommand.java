package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.project.Project;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Removes a person from a project's conversation through its transport. */
@Command(
        name = "remove",
        mixinStandardHelpOptions = true,
        description = "Removes a person from a project's conversation.")
public class TalkRemoveCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = {"-p", "--project"},
            required = true,
            paramLabel = "<name>",
            description = "The project, as 'porelo project list' prints it.")
    private String projectName;

    @Option(
            names = "--conversation",
            required = true,
            paramLabel = "<name>",
            description = "The conversation, as the starts of its tasks named it.")
    private String conversation;

    @Parameters(index = "0", paramLabel = "<person>", description = "Whom to remove.")
    private String person;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final Project project = GateSupport.byName(context, projectName);
        final PrintWriter err = spec.commandLine().getErr();
        final Conversations.Removal removed;
        try {
            removed =
                    Conversations.remove(
                            context, project, Conversations.named(project, conversation), person);
        } catch (Conversations.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ex.missing() != null || ex.code() == 64 ? 64 : ex.code() == 17 ? 1 : 69;
        }
        final PrintWriter out = spec.commandLine().getOut();
        if (removed.kept()) {
            out.println(
                    "removed   "
                            + person
                            + " from "
                            + projectName
                            + "'s conversation "
                            + conversation
                            + "; their account "
                            + removed.user()
                            + " stays: "
                            + removed.why());
        } else {
            out.println(
                    "removed   "
                            + person
                            + (removed.user().isEmpty()
                                    ? " (nothing was left in the room)"
                                    : " (" + removed.user() + ")"));
        }
        out.flush();
        return 0;
    }
}
