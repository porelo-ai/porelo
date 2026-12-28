package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.TerminalQuestions;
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

    /** Who chooses where several are open; nobody without a terminal. */
    private Offer.Asker asker = Offer.atTerminal() ? TerminalQuestions.asker() : Offer.Asker.NOBODY;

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

    /** Reads the machine through these parts and has this one choose instead. */
    void use(final CheckoutReview.Parts parts, final Offer.Asker asker) {
        this.parts = parts;
        this.asker = asker;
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
                            .chosen(here, url, online, agent, prompt, this::chosen);
        } catch (CheckoutReview.Refused ex) {
            return refused(ex.exit(), String.valueOf(ex.getMessage()));
        }
        return starting.run(review);
    }

    /**
     * Shows the pull requests open from the branch and has the person choose one, if one is there.
     */
    private OpenPullRequests.@Nullable Open chosen(
            final String branch, final List<OpenPullRequests.Open> open) {
        final boolean asks = asker != Offer.Asker.NOBODY;
        final PrintWriter err = spec.commandLine().getErr();
        err.println(
                "porelo: several pull requests are open from " + TerminalText.line(branch) + ":");
        final List<String> lines = lines(open);
        final int width = String.valueOf(lines.size()).length();
        for (int at = 0; at < lines.size(); at++) {
            err.println(
                    "    "
                            + (asks ? padded(String.valueOf(at + 1), width) + "  " : "")
                            + lines.get(at));
        }
        err.flush();
        final String answer = asks ? asker.ask("Which one? [1-" + open.size() + "]") : null;
        // At most nine digits, which an int holds.
        if (answer == null || !answer.strip().matches("[0-9]{1,9}")) {
            return null;
        }
        final int number = Integer.parseInt(answer.strip());
        return number >= 1 && number <= open.size() ? open.get(number - 1) : null;
    }

    /** One line per pull request, its columns aligned; what the forge does not say is left out. */
    private static List<String> lines(final List<OpenPullRequests.Open> open) {
        final List<List<String>> rows =
                open.stream()
                        .map(
                                each ->
                                        List.of(
                                                "#"
                                                        + each.number()
                                                        + (each.target() == null
                                                                ? ""
                                                                : " into "
                                                                        + TerminalText.line(
                                                                                each.target())),
                                                TerminalText.line(each.title()).strip(),
                                                TerminalText.line(each.ref().url().toString())))
                        .toList();
        final int first = widest(rows, 0);
        final int title = widest(rows, 1);
        return rows.stream()
                .map(
                        row ->
                                padded(row.get(0), first)
                                        + "  "
                                        + (title == 0 ? "" : padded(row.get(1), title) + "  ")
                                        + row.get(2))
                .toList();
    }

    private static int widest(final List<List<String>> rows, final int column) {
        return rows.stream().mapToInt(row -> length(row.get(column))).max().orElse(0);
    }

    private static String padded(final String text, final int width) {
        return text + " ".repeat(Math.max(0, width - length(text)));
    }

    private static int length(final String text) {
        return text.codePointCount(0, text.length());
    }

    private int refused(final int exit, final String said) {
        spec.commandLine().getErr().println("porelo: " + TerminalText.line(said));
        spec.commandLine().getErr().flush();
        return exit;
    }
}
