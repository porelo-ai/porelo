package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.project.Project;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Lists the people who joined a project's conversation. */
@Command(
        name = "members",
        mixinStandardHelpOptions = true,
        description = "Lists who has joined a project's conversation.")
public class TalkMembersCommand implements Callable<Integer>, PoreloFactory.ContextAware {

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
        final Chat chat;
        try {
            chat = Conversations.named(project, conversation);
        } catch (final Conversations.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        }
        // As join and remove answer: without it, "nobody has joined" named a conversation that no
        // transport here keeps.
        final String refused = new TaskConversations(context).untransported(project);
        if (refused != null) {
            err.println("porelo: " + refused);
            err.flush();
            return 69;
        }
        final PrintWriter out = spec.commandLine().getOut();
        final Map<String, String> members = Conversations.members(context, project, chat);
        if (members.isEmpty()) {
            out.println("nobody has joined " + chat);
        } else {
            out.printf("%-16s %s%n", "PERSON", "ACCOUNT");
            members.forEach((person, account) -> out.printf("%-16s %s%n", person, account));
        }
        out.flush();
        return 0;
    }
}
