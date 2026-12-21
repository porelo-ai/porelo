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
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Lets a person into a project's conversation - its room - with an account made for them, and shows
 * the login once.
 *
 * <p>Being in the conversation lets them read and write there. Their messages reach a task only
 * once their key is listed for a peer, as anyone's.
 */
@Command(
        name = "join",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Lets a person into a project's conversation, and shows their login once.")
public class TalkJoinCommand implements Callable<Integer>, PoreloFactory.ContextAware {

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

    @Parameters(index = "0", paramLabel = "<person>", description = "Whom the account is for.")
    private String person;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Project project = GateSupport.byName(context, projectName);
        final Chat chat;
        try {
            chat = Conversations.named(project, conversation);
        } catch (final Conversations.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        }
        final Map<?, ?> said;
        try {
            said = new TaskConversations(context).join(context, project, chat, person);
        } catch (TransportLifecycle.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ex.vaultShut() ? ex.code() : ex.code() == 17 ? 1 : 69;
        }
        // Shown once, never kept: the transport's own words, which carry the password.
        out.println(
                said.get("shown") instanceof String shown && !shown.isBlank()
                        ? shown.strip()
                        : "joined    " + person);
        out.flush();
        return 0;
    }
}
