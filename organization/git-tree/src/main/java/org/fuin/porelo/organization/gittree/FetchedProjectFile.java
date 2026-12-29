package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.util.List;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.ProjectFiles;

/** Owns a fetched copy without reading its file until the caller supplies checked keys. */
final class FetchedProjectFile implements ProjectFiles.Fetched {
    @FunctionalInterface
    interface Judging {
        ProjectFiles.Read judge(TreeRepository repository, List<SigningKey> keys)
                throws IOException;
    }

    private final TreeRepository repository;
    private final Judging judging;
    private boolean closed;
    private boolean judged;

    FetchedProjectFile(TreeRepository repository, Judging judging) {
        this.repository = repository;
        this.judging = judging;
    }

    @Override
    public ProjectFiles.Read judge(List<SigningKey> keys) throws IOException {
        if (closed || judged)
            throw new IllegalStateException("the fetched copy is no longer unread");
        CalledOff.check();
        judged = true;
        try {
            final ProjectFiles.Read read = judging.judge(repository, keys);
            CalledOff.check();
            return read;
        } catch (OrganizationUnreachable ex) {
            CalledOff.passOn(ex);
            return ProjectFiles.Read.cannotSay(ex.cause());
        } catch (CommandException ex) {
            CalledOff.passOn(ex);
            return ProjectFiles.Read.cannotSay(GitFailures.ofRun(ex).cause());
        }
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            repository.close();
        }
    }
}
