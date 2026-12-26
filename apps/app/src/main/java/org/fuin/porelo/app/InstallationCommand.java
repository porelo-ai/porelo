package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.identity.AnswerText;
import org.fuin.porelo.app.model.MachineInstallation;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.feature.FeatureHolder;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Prints what this machine carries of Porelo: the installation's kind and each feature's state with
 * its holders, read by the same reader the daemon's {@code Installation} answers from, needing
 * neither the daemon nor an open vault.
 */
@Command(
        name = "installation",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Prints the installation's kind and each feature's state and holders. Exit 0, 69"
                        + " when the installation's kind cannot be read.")
public class InstallationCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The installation's kind cannot be read: nothing is printed as minimal. */
    static final int UNREAD = 69;

    @Option(names = "--json", description = "Answers as the daemon's Installation does.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final MachineInstallation.Answer answer;
        try {
            answer = MachineInstallation.of(context).read();
        } catch (MachineInstallation.Unread ex) {
            final PrintWriter err = spec.commandLine().getErr();
            err.println("porelo installation: " + AnswerText.printable(ex.getMessage()));
            err.flush();
            return UNREAD;
        }
        if (json) {
            out.println(Json.write(AnswerText.printable(answer.json())));
        } else {
            out.println("installation: " + answer.kind());
            for (final MachineInstallation.Feature feature : answer.features()) {
                out.println(AnswerText.printable(line(feature)));
                for (final FeatureHolder holder : feature.holders()) {
                    out.println("  held by " + AnswerText.printable(holder.line()));
                }
            }
        }
        out.flush();
        return 0;
    }

    /**
     * One feature's line: its name and state, whether it stood before Porelo, where a run stopped,
     * what is missing or why it is unread.
     */
    static String line(final MachineInstallation.Feature feature) {
        final StringBuilder line =
                new StringBuilder(feature.name()).append(": ").append(feature.state());
        if (feature.stopped() != null) {
            line.append(" (stopped while ").append(feature.stopped()).append(')');
        }
        if (feature.before()) {
            line.append(" (already on this machine)");
        }
        if (!feature.missing().isEmpty()) {
            line.append(", missing: ").append(String.join(", ", feature.missing()));
        }
        if (feature.reason() != null) {
            line.append(": ").append(feature.reason());
        }
        return line.toString();
    }
}
