package org.fuin.porelo.app.task;

import org.fuin.porelo.app.account.ForgeFactsView;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.BuildsNeed;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.ProjectException;

/**
 * Reads the credential that answers what the project's builds need, for a question to the forge.
 */
final class BuildTarget {
    private BuildTarget() {}

    static Target of(
            final PoreloContext context,
            final String upstream,
            final String api,
            final Builds builds) {
        return of(context, upstream, api, builds, HostCentral.ATTRIBUTES);
    }

    /**
     * Reads what opening a task's pull request carries.
     *
     * <p>On a host the builds credential is the person's own token, and a pull request opened with
     * it names the person as its author, whose approval the forge then refuses. So there it is
     * opened with the task's own forge token, which the host made for the task's account at its
     * start, and with nothing else: without that token no pull request is opened.
     *
     * @param fromHost Whether the builds come from the host's file.
     * @param container The task's container, whose own token is asked for.
     */
    static Target pullRequest(
            final PoreloContext context,
            final String upstream,
            final String api,
            final boolean fromHost,
            final String container) {
        if (!fromHost) {
            return pullRequest(context, upstream, reviewInstance(context, upstream, container));
        }
        if (context.readableCredentials().isEmpty()) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.VAULT_SHUT,
                    "the vault is shut, so Porelo cannot read the task's own forge token; it opens"
                            + " the pull request once the vault is unlocked");
        }
        final String token = new TaskSecrets(context).forgeToken(container).orElse("");
        if (token.isBlank()) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING,
                    "the task's own forge token for "
                            + container
                            + " is not in the vault or could not be read, so its pull request is"
                            + " not opened: on a host it is opened as the task, never with the"
                            + " person's token, whose approval the forge would then refuse");
        }
        return new Target(upstream, api, token);
    }

    /** Lends only for the same resolved instance whose adapter will receive the call. */
    static Target pullRequest(
            final PoreloContext context,
            final String upstream,
            final org.fuin.porelo.core.project.ServiceInstance instance) {
        final NeedCredentials needs = new NeedCredentials(context);
        final var repository = NeedCredentials.reviewAddress(upstream, instance);
        final var need = NeedCredentials.reviewNeed(repository, "open", instance, null);
        final org.fuin.porelo.core.credential.Credential picked;
        try {
            picked =
                    instance.credential() == null
                            ? needs.answer(need)
                            : needs.named(instance.credential(), need);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING, String.valueOf(ex.getMessage()));
        }
        final org.fuin.porelo.vault.VaultEntry secret;
        try {
            secret = needs.secretOf(picked);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING, String.valueOf(ex.getMessage()));
        }
        if (secret == null || secret.value().isBlank())
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING,
                    "no secret can be lent for " + need.words());
        // The instance's own address as the API: an empty one is the forge's public API, which a
        // self-hosted instance's token must never reach.
        return new Target(repository.toString(), instance.address(), secret.value());
    }

    /** Reads the asking task's project before resolving its review service. */
    static org.fuin.porelo.core.project.ServiceInstance reviewInstance(
            final PoreloContext context, final String upstream, final String container) {
        try {
            final String project =
                    switch (new TaskIdentities(context).lookup(container, null)) {
                        case TaskIdentities.Found found -> found.identity().project();
                        case TaskIdentities.Refused refused ->
                                throw new org.fuin.porelo.core.project.ProjectException(
                                        refused.said());
                    };
            return new NeedCredentials(context)
                    .reviewRepositoryInstance(
                            upstream, GateSupport.byName(context, project).reviews());
        } catch (org.fuin.porelo.core.credential.CredentialRefusal
                | org.fuin.porelo.core.project.ProjectException ex) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING, String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Reads the credential for one question to the forge: the one the project names or the one the
     * need of the builds picks, by the instance, the service and the function.
     *
     * @param attributes Where the host's forge settings' ownership is read from.
     * @throws BuildWatch.NotNow When no credential answers, the vault is shut, or the value is not
     *     held, each told as the person fixes it.
     * @throws ProjectException When the API is at another host than the instance's and no installed
     *     adapter declares it for the instance's host, or is no address a token is lent to.
     */
    static Target of(
            final PoreloContext context,
            final String upstream,
            final String api,
            final Builds builds,
            final org.fuin.porelo.wire.RootOwnedFile.Attributes attributes) {
        // The instance's token goes to its own host, or to the API host an installed adapter
        // declares for it; asked before any credential is read.
        final String elsewhere =
                ForgeFactsView.reused(context)
                        .apiElsewhere(builds.address(), api, builds.adapter());
        if (elsewhere != null) {
            throw new ProjectException(elsewhere);
        }
        if (!ReviewAddress.isLendable(api)) {
            throw new ProjectException(
                    "'builds.api' is "
                            + api
                            + ", to which no token is lent: over plain http only this host's own"
                            + " forge is, named as http://127.0.0.1:<port>/");
        }
        final NeedCredentials needs = new NeedCredentials(context);
        final Credential found;
        try {
            found = BuildsNeed.credential(needs, builds, upstream);
        } catch (NoCredential none) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING,
                    missing(context, builds, upstream, null, attributes).words()
                            + "; "
                            + remedy(context, builds, upstream, null, attributes));
        } catch (CredentialRefusal ex) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING, String.valueOf(ex.getMessage()));
        }
        if (found.source() == Credential.Source.VAULT && context.readableCredentials().isEmpty()) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.VAULT_SHUT,
                    "the vault is shut, so Porelo cannot read the credential '"
                            + found.id()
                            + "'; it asks the forge again once the vault is unlocked");
        }
        final String token = BuildsNeed.token(needs, found);
        if (token == null) {
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.ENTRY_MISSING,
                    missing(context, builds, upstream, found, attributes).words()
                            + "; "
                            + remedy(context, builds, upstream, found, attributes));
        }
        return new Target(upstream, api, token);
    }

    private static MissingCredential missing(
            final PoreloContext context,
            final Builds builds,
            final String upstream,
            final @org.jspecify.annotations.Nullable Credential found,
            final org.fuin.porelo.wire.RootOwnedFile.Attributes attributes) {
        return MissingCredential.builds(
                BuildsNeed.of(builds, upstream, BuildsNeed.READ_STATUS),
                builds.credential(),
                found,
                builds.adapter(),
                "restart",
                hostForge(context, builds, attributes));
    }

    private static String remedy(
            final PoreloContext context,
            final Builds builds,
            final String upstream,
            final @org.jspecify.annotations.Nullable Credential found,
            final org.fuin.porelo.wire.RootOwnedFile.Attributes attributes) {
        return "run "
                + String.join(
                        " ", missing(context, builds, upstream, found, attributes).storeCommand())
                + " on this machine";
    }

    private static boolean hostForge(
            final PoreloContext context,
            final Builds builds,
            final org.fuin.porelo.wire.RootOwnedFile.Attributes attributes) {
        try {
            return BuildsNeed.onHostForge(context, builds, attributes);
        } catch (ProjectException ex) {
            return false;
        }
    }
}
