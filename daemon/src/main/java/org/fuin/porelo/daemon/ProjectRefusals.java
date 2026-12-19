package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.DefaultProposal;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/**
 * The errors the project methods answer with, each built in one place from the refusal of the
 * area's code it answers.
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
     * @throws VarlinkException {@code NotProposable}, {@code NoSuchDefaultRepository}, {@code
     *     EcosystemsNotListed} or {@code Failed}.
     */
    static <T> T proposing(final Proposing<T> step) {
        try {
            return step.run();
        } catch (DefaultProposal.NotProposable ex) {
            throw new VarlinkException(INTERFACE + ".NotProposable", Map.of("reason", ex.reason()));
        } catch (DefaultProposal.NoSuchRepository ex) {
            throw noSuchDefaultRepository(String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.ecosystem.api.EcosystemException ex) {
            throw new VarlinkException(
                    INTERFACE + ".EcosystemsNotListed",
                    Map.of("detail", RegistryText.printable(String.valueOf(ex.getMessage()))));
        } catch (IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            RegistryText.printable(
                                    FileFailure.said("no proposal could be made", ex))));
        }
    }

    /**
     * A refusal of the area's code that says what is wrong in its message.
     *
     * @param ex The refusal.
     * @return {@code Failed} with its message.
     */
    static VarlinkException failed(final Exception ex) {
        return failed(ex.getMessage());
    }

    /**
     * A refusal said in the area's own words.
     *
     * @param message The words.
     * @return {@code Failed} with them.
     */
    static VarlinkException failed(final @Nullable String message) {
        return new VarlinkException(
                INTERFACE + ".Failed", Map.of("message", String.valueOf(message)));
    }

    /**
     * A file that could not be written, said as a person can act on it.
     *
     * @param what What could not be done.
     * @param ex Why.
     * @return {@code Failed} with the words.
     */
    static VarlinkException failed(final String what, final IOException ex) {
        return new VarlinkException(
                INTERFACE + ".Failed", Map.of("message", FileFailure.said(what, ex)));
    }

    /**
     * A method that answers only a caller that streams.
     *
     * @param method The method.
     * @return {@code StreamRequired} naming it.
     */
    static VarlinkException streamRequired(final String method) {
        return new VarlinkException(INTERFACE + ".StreamRequired", Map.of("method", method));
    }

    /**
     * A repository 'default' does not have.
     *
     * @param name Its name, as the call gave it.
     * @return {@code NoSuchDefaultRepository} naming it.
     */
    static VarlinkException noSuchDefaultRepository(final String name) {
        return new VarlinkException(INTERFACE + ".NoSuchDefaultRepository", Map.of("name", name));
    }

    /**
     * A repository of 'default' that tasks still work on.
     *
     * @param name Its name.
     * @param tasks The tasks.
     * @return {@code DefaultRepositoryInUse} naming both.
     */
    static VarlinkException defaultRepositoryInUse(final String name, final List<String> tasks) {
        return new VarlinkException(
                INTERFACE + ".DefaultRepositoryInUse", Map.of("name", name, "tasks", tasks));
    }

    /**
     * A project this machine does not list.
     *
     * @param project Its name, as the call gave it.
     * @return {@code NoSuchProject} naming it.
     */
    static VarlinkException noSuchProject(final String project) {
        return new VarlinkException(INTERFACE + ".NoSuchProject", Map.of("project", project));
    }

    /**
     * A path that is in no checkout.
     *
     * @param checkout The path.
     * @return {@code NoSuchCheckout} naming it.
     */
    static VarlinkException noSuchCheckout(final String checkout) {
        return new VarlinkException(INTERFACE + ".NoSuchCheckout", Map.of("checkout", checkout));
    }

    /**
     * A checkout of another repository than the one added.
     *
     * @param ex The refusal.
     * @return {@code NotThatCheckout} naming it and where it is from.
     */
    static VarlinkException notThatCheckout(final DefaultAddition.NotThatCheckout ex) {
        return new VarlinkException(
                INTERFACE + ".NotThatCheckout",
                Map.of("checkout", ex.checkout(), "origin", ex.origin()));
    }

    /**
     * A removal this machine may not make.
     *
     * @param ex The refusal.
     * @return {@code NotAllowed} with its message.
     */
    static VarlinkException notAllowed(final Exception ex) {
        return new VarlinkException(
                INTERFACE + ".NotAllowed", Map.of("message", String.valueOf(ex.getMessage())));
    }

    /**
     * The answer of the retired {@code DeployKey}.
     *
     * @param host The host the repository's address names, or {@code <host>}.
     * @return {@code DeployKeyRefused} saying how git reaches it instead.
     */
    static VarlinkException deployKeyRefused(final String host) {
        return new VarlinkException(
                INTERFACE + ".DeployKeyRefused",
                Map.of(
                        "message",
                        "Porelo makes no deploy keys; git reaches the repository with your own ssh"
                                + " key (an ssh address) or your token declared as a credential"
                                + " for "
                                + host
                                + " (an https address)"));
    }
}
