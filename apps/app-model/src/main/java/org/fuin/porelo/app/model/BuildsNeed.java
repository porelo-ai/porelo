package org.fuin.porelo.app.model;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * What reading a project's builds needs: the person's credential at the builds' instance for the
 * service {@code build}, found as git's and a review's are, by the instance, the service and
 * function and the holder, and never by a name.
 *
 * <p>The project file may name one credential by its id, where a person settled the choice; it must
 * then fit the need. An organization that reads builds with a token of its own stores it as an
 * exception for {@code build}, which is chosen over the person's credential for the whole instance.
 */
public final class BuildsNeed {

    /** The service a build reader serves. */
    public static final String SERVICE = "build";

    /** The function that tells a branch's head and a commit's verdict. */
    public static final String READ_STATUS = "read-status";

    /** The function that reads a job's log. */
    public static final String READ_LOG = "read-log";

    /** A build reader is given a token alone. */
    static final Set<String> KINDS = Set.of("token");

    private BuildsNeed() {}

    /**
     * States what reading builds needs.
     *
     * @param builds The project's builds.
     * @param repository The address of the repository they are of, so that a credential for a part
     *     of the instance answers for what lies in it; {@code null} when none is known.
     * @param function {@link #READ_STATUS} or {@link #READ_LOG}.
     * @return The need, held by the person.
     */
    public static CredentialNeed of(
            final Builds builds, final @Nullable String repository, final String function) {
        return new CredentialNeed(
                instance(builds, repository),
                SERVICE,
                function,
                NeedCredentials.PERSON,
                null,
                null);
    }

    /** A repository at another host, or whose path names no part, asks at the whole instance. */
    private static Credential.Instance instance(
            final Builds builds, final @Nullable String repository) {
        final Credential.Instance whole =
                new Credential.Instance(builds.adapter(), builds.address(), null);
        final String path =
                repository == null ? null : SourceBuilds.path(builds.address(), repository);
        if (path == null) {
            return whole;
        }
        try {
            return new Credential.Instance(builds.adapter(), builds.address(), path);
        } catch (final CredentialException ex) {
            return whole;
        }
    }

    /**
     * Finds the credential that reads the builds: the one the project names, else the one the need
     * picks. The same credential must answer the verdicts and the logs, as one token is given to
     * the reader for both.
     *
     * @param needs Where the credentials are read from.
     * @param builds The project's builds.
     * @param repository The address of the repository they are of, or {@code null}.
     * @return The credential; no secret has been read.
     * @throws CredentialRefusal Naming the need, when none or two answer it, or when the verdicts
     *     and the logs would be read with two.
     */
    public static Credential credential(
            final NeedCredentials needs, final Builds builds, final @Nullable String repository) {
        final Credential status = answer(needs, builds, repository, READ_STATUS);
        final Credential logs = answer(needs, builds, repository, READ_LOG);
        if (!status.id().equals(logs.id())) {
            throw new CredentialRefusal(
                    "COLLIDES",
                    "the builds at "
                            + builds.adapter()
                            + "@"
                            + builds.address()
                            + " are read with '"
                            + status.id()
                            + "' for their verdicts and with '"
                            + logs.id()
                            + "' for their logs; one credential has to serve both");
        }
        return status;
    }

    private static Credential answer(
            final NeedCredentials needs,
            final Builds builds,
            final @Nullable String repository,
            final String function) {
        final CredentialNeed need = of(builds, repository, function);
        if (builds.credential() == null) {
            return needs.answerKinds(need, KINDS);
        }
        try {
            return needs.named(builds.credential(), need, KINDS);
        } catch (NoCredential none) {
            if (!needs.holds(builds.credential())) {
                throw none;
            }
            // It exists: declaring it again would not make it fit.
            throw new CredentialRefusal(
                    "DOES_NOT_FIT",
                    "credential '" + builds.credential() + "' does not fit " + need.words());
        }
    }

    /**
     * Reads the token that reads the builds, from where the credential's record says it lies.
     *
     * @param needs Where the credentials and the vault are read from.
     * @param credential What {@link #credential} found.
     * @return The token, or {@code null} when it is not there.
     */
    public static @Nullable String token(final NeedCredentials needs, final Credential credential) {
        try {
            return needs.value(credential, null);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            // A sign-in that ended or could not be renewed lends no token.
            return null;
        }
    }

    /**
     * Tells whether what was missing is there now: a credential answers the same need and its value
     * can be read.
     *
     * @param context The machine.
     * @param missing What was missing.
     * @param named Whether the project names the credential; when it does not, the need is asked
     *     again and any credential that answers it now counts, not the one that was found.
     * @return Whether the builds could now be read.
     */
    public static boolean answered(
            final PoreloContext context, final MissingCredential missing, final boolean named) {
        final NeedCredentials needs = new NeedCredentials(context);
        try {
            final Credential found =
                    named && missing.credential() != null
                            ? needs.named(missing.credential(), missing.need(), KINDS)
                            : needs.answerKinds(missing.need(), KINDS);
            return token(needs, found) != null;
        } catch (CredentialRefusal ex) {
            return false;
        }
    }

    /**
     * Tells whether the builds' instance is this host's own forge, whose person token {@code porelo
     * host forge-token} declares.
     *
     * @param context The machine.
     * @param builds The project's builds.
     * @param attributes Where the forge settings' ownership is read from.
     * @return Whether it is, by the forge settings the host's root keeps.
     * @throws ProjectException When this machine is a host whose forge settings do not read or name
     *     no adapter.
     */
    public static boolean onHostForge(
            final PoreloContext context,
            final Builds builds,
            final RootOwnedFile.Attributes attributes) {
        final HostForgeSettings settings = hostForge(context, builds.address(), attributes);
        if (settings == null) {
            return false;
        }
        final Path conf = context.paths().hostDirectory().resolve("forge.conf");
        if (settings.validAccount() && settings.adapter().isEmpty()) {
            throw new ProjectException(
                    String.valueOf(HostForgeSettings.refusal(settings, conf, true)));
        }
        return settings.adapter().equals(builds.adapter());
    }

    /**
     * Tells what is missing for the builds, or that nothing is.
     *
     * <p>No credential answering the need is known from the credentials file alone, whatever the
     * vault; a credential whose value the vault does not hold is known only with the vault open.
     *
     * @param context The machine.
     * @param builds The project's builds.
     * @param repository The address of the repository they are of, or {@code null}.
     * @param afterStore What it takes after the store command ran.
     * @param attributes Where the forge settings' ownership is read from.
     * @return What is missing, with the store command, or {@code null} when the builds can be read.
     * @throws ProjectException When two credentials answer, or the forge settings do not read.
     */
    public static @Nullable MissingCredential missing(
            final PoreloContext context,
            final Builds builds,
            final @Nullable String repository,
            final String afterStore,
            final RootOwnedFile.Attributes attributes) {
        final boolean host = onHostForge(context, builds, attributes);
        final NeedCredentials needs = new NeedCredentials(context);
        final CredentialNeed need = of(builds, repository, READ_STATUS);
        final Credential found;
        try {
            found = credential(needs, builds, repository);
        } catch (NoCredential none) {
            return MissingCredential.builds(
                    need, builds.credential(), null, builds.adapter(), afterStore, host);
        } catch (CredentialRefusal ex) {
            throw new ProjectException(String.valueOf(ex.getMessage()));
        }
        if (found.source() == Credential.Source.VAULT && context.readableCredentials().isEmpty()) {
            // A shut vault cannot establish that a value is missing.
            return null;
        }
        if (token(needs, found) != null) {
            return null;
        }
        return MissingCredential.builds(
                need, builds.credential(), found, builds.adapter(), afterStore, host);
    }

    /**
     * Returns the host's own forge settings when root's {@code forge.conf} names a forge and the
     * address is its forge's; whether the host program is there decides nothing.
     *
     * @param context The machine.
     * @param address The address to place.
     * @param attributes Where the forge settings' ownership is read from.
     * @return The settings, or {@code null} off a host or for another address.
     * @throws ProjectException When the forge settings exist and do not read.
     */
    public static @Nullable HostForgeSettings hostForge(
            final PoreloContext context,
            final String address,
            final RootOwnedFile.Attributes attributes) {
        final URI uri = URI.create(address);
        final String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
        final String name = String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme)
                || !("127.0.0.1".equals(name)
                        || "localhost".equals(name)
                        || "[::1]".equals(name))) {
            return null;
        }
        final Path conf = context.paths().hostDirectory().resolve("forge.conf");
        if (!Files.exists(conf, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        final HostForgeSettings settings = HostForgeSettings.read(conf, attributes);
        if (settings == null) {
            throw new ProjectException(
                    "the host's forge settings at "
                            + conf
                            + " are not root's or do not read, so the builds at "
                            + address
                            + " cannot be told from the host's own forge; repair them or name a"
                            + " credential in 'builds.credential'");
        }
        return settings.validPort() && settings.port() == uri.getPort() ? settings : null;
    }
}
