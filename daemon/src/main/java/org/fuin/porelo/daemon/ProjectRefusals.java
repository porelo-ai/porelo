package org.fuin.porelo.daemon;

import java.io.IOException;
import org.fuin.porelo.app.model.DefaultProposal;
import org.fuin.porelo.contracts.daemon.common.EcosystemsNotListed;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.projects.DeployKeyRefused;
import org.fuin.porelo.contracts.daemon.projects.NoSuchDefaultRepository;
import org.fuin.porelo.contracts.daemon.projects.NotProposable;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.vault.RegistryText;

/**
 * The errors of the project calls that take more than naming them: each built in one place from the
 * refusal of the area's code it answers.
 */
final class ProjectRefusals {

    private ProjectRefusals() {}

    /** One step of a proposal, which may be refused. */
    @FunctionalInterface
    interface Proposing<T> {
        T run() throws DefaultProposal.NotProposable, DefaultProposal.NoSuchRepository, IOException;
    }

    /**
     * Runs a step of a proposal, each refusal its named error.
     *
     * @param <T> What the step answers.
     * @param step The step.
     * @return What it answered.
     * @throws ContractException {@code NotProposable}, {@code NoSuchDefaultRepository}, {@code
     *     EcosystemsNotListed} or {@code Failed}.
     */
    static <T> T proposing(final Proposing<T> step) {
        try {
            return step.run();
        } catch (DefaultProposal.NotProposable ex) {
            throw new NotProposable(ex.reason());
        } catch (DefaultProposal.NoSuchRepository ex) {
            throw new NoSuchDefaultRepository(String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.ecosystem.api.EcosystemException ex) {
            throw new EcosystemsNotListed(RegistryText.printable(String.valueOf(ex.getMessage())));
        } catch (IOException ex) {
            throw new Failed(
                    RegistryText.printable(FileFailure.said("no proposal could be made", ex)));
        }
    }

    /**
     * A refusal of the area's code that says what is wrong in its message.
     *
     * @param ex The refusal.
     * @return {@code Failed} with its message.
     */
    static Failed failed(final Exception ex) {
        return new Failed(String.valueOf(ex.getMessage()));
    }

    /**
     * A file that could not be written, said as a person can act on it.
     *
     * @param what What could not be done.
     * @param ex Why.
     * @return {@code Failed} with the words.
     */
    static Failed failed(final String what, final IOException ex) {
        return new Failed(FileFailure.said(what, ex));
    }

    /**
     * The answer of the retired {@code DeployKey}.
     *
     * @param host The host the repository's address names, or {@code <host>}.
     * @return {@code DeployKeyRefused} saying how git reaches it instead.
     */
    static DeployKeyRefused deployKeyRefused(final String host) {
        return new DeployKeyRefused(
                "Porelo makes no deploy keys; git reaches the repository with your own ssh"
                        + " key (an ssh address) or your token declared as a credential"
                        + " for "
                        + host
                        + " (an https address)");
    }
}
