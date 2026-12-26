package org.fuin.porelo.app.project;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Shows what nothing on this machine owns any more, and removes it with {@code --yes}.
 *
 * <p>Without {@code --yes} it removes nothing: deleting is the one thing a person sees first. What
 * holds work - a push nobody reviewed, a stopped task's workspace, a message waiting for a person -
 * is listed and kept unless {@code --including-work} says otherwise.
 */
@Command(
        name = "prune",
        mixinStandardHelpOptions = true,
        description =
                "Shows what nothing on this machine owns any more, and removes it with --yes.")
public class PruneCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(names = "--yes", description = "Remove what is listed. Without it nothing is removed.")
    private boolean yes;

    @Option(names = "--no-input", description = "Ask nothing: list, and remove only with --yes.")
    private boolean noInput;

    /** Who is asked to remove what is listed: this process's terminal, or nobody without one. */
    Offer.Asker asker = Offer.atTerminal() ? TerminalQuestions.asker() : Offer.Asker.NOBODY;

    @Option(
            names = "--including-work",
            description =
                    "Remove what holds work nobody has looked at too: a push"
                            + " nobody reviewed, a stopped task's workspace, a message waiting for a person.")
    private boolean includingWork;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        // A deploy key left over is found only in the vault: at a terminal a shut vault is opened
        // for this alone.
        context.openIfShut(true, false, spec.commandLine().getErr());
        final PrintWriter out = spec.commandLine().getOut();
        final Prune.Result result = new Prune(context).run(yes, includingWork);
        if (!result.found() && result.unchecked().isEmpty()) {
            out.println("Nothing left over: everything here belongs to a project or a task.");
            out.flush();
            return 0;
        }
        report(out, result, yes, false);
        if (!yes && !result.removes().isEmpty()) {
            // What a second command with --yes would remove is asked here instead, no by default:
            // removing is the one step a person decides, and the list they decide on is the one
            // just shown.
            if (!noInput && asker != Offer.Asker.NOBODY) {
                out.flush();
                if (new Offer(asker, false, false, new PrintWriter(out, true))
                        .confirm(
                                result.removes().size() + " left over listed above",
                                "Remove them now?",
                                "",
                                true)) {
                    // What went and what could not be removed are said; what is kept and what
                    // was not looked at stood in the list just answered.
                    final Prune.Result done = new Prune(context).run(true, includingWork);
                    if (done.removes().isEmpty()
                            && done.keeps().stream()
                                    .noneMatch(item -> item.holds().startsWith("not removed"))) {
                        out.println("Nothing was left to remove.");
                    }
                    report(out, done, true, true);
                    out.flush();
                    return 0;
                }
                out.println("Nothing was removed.");
            } else {
                out.println("Nothing was removed. 'porelo prune --yes' removes what would be.");
            }
        }
        out.flush();
        return 0;
    }

    /**
     * Shows what a prune removed or would remove, what it kept, what it could not remove and what
     * it did not look at; after an answer, only what went and what could not be removed.
     */
    private void report(
            final PrintWriter out,
            final Prune.Result result,
            final boolean applied,
            final boolean answered) {
        final java.util.List<Prune.Item> kept =
                result.keeps().stream()
                        .filter(item -> !item.holds().startsWith("not removed"))
                        .toList();
        final java.util.List<Prune.Item> failed =
                result.keeps().stream()
                        .filter(item -> item.holds().startsWith("not removed"))
                        .toList();
        if (!result.removes().isEmpty()) {
            out.println(applied ? "Removed:" : "Would be removed - nothing is, without --yes:");
            result.removes().forEach(item -> show(out, item, null));
            out.println();
        }
        if (!kept.isEmpty() && !answered) {
            out.println(
                    "Kept, because it may hold work nobody has looked at"
                            + (includingWork ? ":" : " - --including-work removes it too:"));
            kept.forEach(item -> show(out, item, item.holds()));
            out.println();
        }
        if (!failed.isEmpty()) {
            out.println("Could not be removed:");
            failed.forEach(item -> show(out, item, item.holds()));
            out.println();
        }
        if (!result.unchecked().isEmpty() && !answered) {
            out.println("Not looked at:");
            result.unchecked().forEach(said -> out.println("  " + said));
            out.println();
        }
    }

    /**
     * Shows one thing found: its kind and name on a line of its own, then why it is kept, then what
     * of it there is - one to a line for a project, whose list is long, and on the same line for
     * anything else.
     */
    private static void show(
            final PrintWriter out,
            final Prune.Item item,
            final @org.jspecify.annotations.Nullable String why) {
        if ("PROJECT".equals(item.kind())) {
            out.println("  " + label(item));
            if (why != null) {
                out.println("      " + why);
            }
            item.what().forEach(each -> out.println("        " + each));
            return;
        }
        out.println(
                "  "
                        + label(item)
                        + (item.what().isEmpty() ? "" : " - " + String.join(", ", item.what()))
                        + (why == null ? "" : " - " + why));
    }

    private static String label(final Prune.Item item) {
        return item.kind().toLowerCase(java.util.Locale.ROOT) + " " + item.name();
    }
}
