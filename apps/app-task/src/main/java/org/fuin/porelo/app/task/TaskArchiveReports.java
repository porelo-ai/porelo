package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.messaging.TalkLogCommand;

/** Renders the existing command reports for a task archive. */
final class TaskArchiveReports {
    private TaskArchiveReports() {}

    /**
     * Returns what Porelo says about a task, rendered by the commands that say it, in this process.
     *
     * @param context The machine.
     * @param container The task.
     * @return File name to text, in order.
     */
    static java.util.Map<String, String> said(final PoreloContext context, final String container) {
        final java.util.Map<String, String> said = new java.util.LinkedHashMap<>();
        said.put("status.txt", rendered(context, TaskStatusCommand.class, container));
        said.put("files.txt", rendered(context, TaskFilesCommand.class, container));
        said.put("talk.txt", rendered(context, TalkLogCommand.class, container));
        return said;
    }

    private static String rendered(
            final PoreloContext context, final Class<?> command, final String container) {
        final java.io.StringWriter text = new java.io.StringWriter();
        final PrintWriter writer = new PrintWriter(text, true);
        // The same code a person runs, so the archive cannot say something the command would not.
        // Its refusal is kept as well: a stopped task has no answer from its container, and an
        // empty file would hide why.
        // By its class: picocli does not ask the factory for an instance it is handed.
        final int code =
                new picocli.CommandLine(command, new PoreloFactory(context))
                        .setOut(writer)
                        .setErr(writer)
                        .execute(container);
        writer.flush();
        return text + (code == 0 ? "" : "(exit " + code + ")\n");
    }
}
