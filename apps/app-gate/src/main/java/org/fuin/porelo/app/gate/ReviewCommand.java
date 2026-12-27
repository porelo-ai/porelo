package org.fuin.porelo.app.gate;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Has an agent review a pull request, and says with {@code open} what is open in a review. */
@Command(
        name = "review",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Has an agent review a pull request of the checkout you stand in. Its comments wait"
                        + " for your release, and a change of code for your approval.",
        subcommands = {ReviewOpenCommand.class})
public class ReviewCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<url>",
            description =
                    "The pull request's address. Default: the one open from the checkout's current"
                            + " branch.")
    private @Nullable String url;

    @Option(
            names = {"-P", "--prompt"},
            paramLabel = "<text>",
            description = "What the agent is told beside the prompt every review is given.")
    private @Nullable String prompt;

    @Option(
            names = "--online",
            description =
                    "Sends the agent's comments at once, without your release. It changes no code"
                            + " then.")
    private boolean online;

    @Option(
            names = "--agent",
            paramLabel = "<name>",
            description = "Agent that reviews. Default: the only one installed.")
    private @Nullable String agent;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private @Nullable ReviewerStarts starts;

    private CheckoutReview.@Nullable Parts parts;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Starts reviews with this.
     *
     * @param starts What starts them.
     * @return This command.
     */
    public ReviewCommand startedBy(final ReviewerStarts starts) {
        this.starts = Objects.requireNonNull(starts, "starts");
        return this;
    }

    /** Reads the machine through these parts instead. */
    void use(final CheckoutReview.Parts parts) {
        this.parts = parts;
    }

    @Override
    public Integer call() {
        final Path here = Path.of(".").toAbsolutePath().normalize();
        final ReviewerStarts starting =
                Objects.requireNonNull(starts, "the binary plugs in what starts a review");
        final ReviewerStarts.Refusal lacking = starting.lacking(here, online, url == null);
        if (lacking != null) {
            return refused(lacking.exit(), lacking.said());
        }
        final ReviewerStarts.Review review;
        try {
            review =
                    new CheckoutReview(parts == null ? CheckoutReview.Parts.of(context) : parts)
                            .chosen(here, url, online, agent, prompt);
        } catch (CheckoutReview.Refused ex) {
            return refused(ex.exit(), String.valueOf(ex.getMessage()));
        }
        return starting.run(review);
    }

    private int refused(final int exit, final String said) {
        spec.commandLine().getErr().println("porelo: " + TerminalText.line(said));
        spec.commandLine().getErr().flush();
        return exit;
    }
}
