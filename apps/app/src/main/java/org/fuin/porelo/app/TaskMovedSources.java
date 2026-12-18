package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.fuin.porelo.app.project.SubtreePlace;
import org.fuin.porelo.app.project.Subtrees;
import org.fuin.porelo.app.project.SubtreesCommand;
import org.fuin.porelo.app.task.MovedSources;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.gate.GateException;

/** Asks and pulls a checkout's sources as {@code porelo task subtrees} does. */
final class TaskMovedSources implements MovedSources {

    @Override
    public List<String> moved(final PoreloContext context, final Path checkout) {
        try {
            // Nothing confirmed, nothing asked: most starts have no source, and a history takes
            // time.
            if (new SubtreeSources(context).all(checkout).isEmpty()) {
                return List.of();
            }
            return new Subtrees(context)
                    .list(SubtreePlace.checkout(checkout)).subtrees().stream()
                            .filter(each -> Boolean.TRUE.equals(each.moved()))
                            .map(SubtreeRow::directory)
                            .toList();
        } catch (final Subtrees.Refused
                | SubtreeSources.Unusable
                | CommandException
                | GateException
                | CredentialException ex) {
            // An offer only: a start that needs what failed here reads it next and refuses in its
            // own words, and one that does not must not fail for it.
            return List.of();
        }
    }

    @Override
    public boolean pull(
            final PoreloContext context,
            final Path checkout,
            final List<String> directories,
            final PrintWriter said) {
        return SubtreesCommand.pull(context, checkout, directories, said, said) == 0;
    }
}
