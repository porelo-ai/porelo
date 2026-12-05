package org.fuin.porelo.app.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.ToolRepository;
import org.jspecify.annotations.Nullable;

/**
 * What reading a package repository needs: the person's credential recorded at the address of the
 * repository's manager and the path below it, for the service {@code packages} and its function
 * {@code read}, found as git's and a review's are, by the instance, the service and function and
 * the holder, and never by a name.
 *
 * <p>One credential without a path answers every repository below its address; a longer path wins;
 * two for one need are refused when stored and, should two be there anyway, when the need is
 * answered. The project file may name one credential by its id, where a person settled the choice;
 * it must then fit the need.
 */
public final class PackagesNeed {

    /** The service a package repository is read through. */
    public static final String SERVICE = "packages";

    /** The function that reads, with GET and HEAD, under the prefix. */
    public static final String READ = "read";

    /** A package repository is read with a login and password, a bearer token or a header. */
    public static final Set<String> KINDS = Set.of("basic", "bearer", "header");

    /**
     * The shortest password of a basic credential: the broker scans what a repository answers for
     * the secret, and a shorter one would cut answers at every word it spells.
     */
    public static final int PASSWORD_LENGTH = 12;

    /** The headers a request's framing uses, which no credential may be sent in. */
    private static final Set<String> RESERVED =
            Set.of("host", "content-length", "transfer-encoding", "connection");

    private static final java.util.regex.Pattern HEADER =
            java.util.regex.Pattern.compile("[A-Za-z0-9-]{1,64}");

    private PackagesNeed() {}

    /**
     * Says why a credential cannot read a package repository, whatever its secret is.
     *
     * @param credential The record.
     * @return What is wrong with it, to follow "the credential"; {@code null} when it fits.
     */
    public static @Nullable String unfit(final Credential credential) {
        return switch (credential.kind()) {
            case "basic" -> {
                final String login = credential.login();
                yield login == null || login.isEmpty() || login.contains(":")
                        ? "is of kind basic and names no login without a ':'"
                        : null;
            }
            case "bearer" -> null;
            case "header" -> {
                final String header = credential.parameters().get("header");
                if (header == null || !HEADER.matcher(header).matches()) {
                    yield "is of kind header and names no header a request can carry";
                }
                yield RESERVED.contains(header.toLowerCase(java.util.Locale.ROOT))
                        ? "is of kind header and names a header a request's framing uses"
                        : null;
            }
            default -> "is no repository credential: it is basic, bearer or header";
        };
    }

    /**
     * Says why a secret cannot be the credential's, without quoting it.
     *
     * @param credential The record.
     * @param secret Its secret.
     * @return What is wrong, to follow "the credential"; {@code null} when it fits.
     */
    public static @Nullable String unfitSecret(final Credential credential, final String secret) {
        if (secret.isEmpty() || secret.chars().anyMatch(each -> each < 0x20 || each == 0x7f)) {
            return "holds no value a header can carry";
        }
        // Scanned for alone, a short password would cut answers at every word it spells; not
        // scanned for, an answer could echo it with the login beside it. So refused.
        return "basic".equals(credential.kind()) && secret.length() < PASSWORD_LENGTH
                ? "is of kind basic with a password shorter than "
                        + PASSWORD_LENGTH
                        + " characters, which cannot be kept out of answers: store a longer one"
                : null;
    }

    /**
     * Tells whether a record's address is the need's origin, port included: a record without a port
     * stands for the default one only, never for any port, as a secret must not go to a service
     * another than the one it was recorded for.
     */
    private static boolean sameOrigin(final Credential credential, final CredentialNeed need) {
        return sameOrigin(credential.instance().address(), need.instance().address());
    }

    /**
     * Tells whether two addresses are one origin: the scheme, the host and the port, a default port
     * as good as none.
     *
     * @param first One address.
     * @param second The other.
     * @return Whether they are.
     */
    static boolean sameOrigin(final String first, final String second) {
        final java.net.URI held = java.net.URI.create(first);
        final java.net.URI wanted = java.net.URI.create(second);
        return held.getScheme().equalsIgnoreCase(wanted.getScheme())
                && held.getHost().equalsIgnoreCase(wanted.getHost())
                && port(held) == port(wanted);
    }

    private static int port(final java.net.URI address) {
        if (address.getPort() >= 0) {
            return address.getPort();
        }
        return "https".equalsIgnoreCase(address.getScheme()) ? 443 : 80;
    }

    /**
     * What one repository of the project resolves to.
     *
     * @param repository The repository as the project declares it.
     * @param credential The credential that answers its need, or {@code null}.
     * @param problem Why the repository is to be read through the broker and cannot be: the
     *     credential it names is not declared or does not fit, two answer it equally, or the one
     *     that does has expired; {@code null} when it can.
     */
    public record Resolved(
            ToolRepository repository, @Nullable Credential credential, @Nullable String problem) {

        /**
         * Tells whether the task reads the repository through the broker, whether or not the broker
         * can serve it: one with no credential and no problem is reached through the egress.
         *
         * @return Whether it is brokered.
         */
        public boolean brokered() {
            return credential != null || problem != null;
        }
    }

    /**
     * States what reading a package repository needs.
     *
     * @param url The repository's address, with the path below its manager.
     * @return The need, held by the person.
     * @throws CredentialException When the address is none a credential can be recorded at.
     */
    public static CredentialNeed of(final String url) {
        final Credential.Instance parsed =
                Credential.Instance.at(ForgeContracts.BUILT_IN_PACKAGES, url);
        final String path = parsed.path() == null ? "" : parsed.path().replaceAll("/+$", "");
        return new CredentialNeed(
                new Credential.Instance(
                        parsed.adapter(), parsed.address(), path.isEmpty() ? null : path),
                SERVICE,
                READ,
                NeedCredentials.PERSON,
                null,
                null);
    }

    /**
     * Finds, for each repository, the credential that reads it: the one the project names, else the
     * one its need picks. No secret is read.
     *
     * @param needs Where the credentials are read from.
     * @param declared The project's tool repositories.
     * @return One row for each, in order.
     * @throws CredentialException When the credentials file cannot be read.
     */
    public static List<Resolved> resolve(
            final NeedCredentials needs, final List<ToolRepository> declared) {
        final List<Resolved> resolved = new ArrayList<>();
        for (final ToolRepository each : declared) {
            resolved.add(resolve(needs, each));
        }
        return List.copyOf(resolved);
    }

    private static Resolved resolve(final NeedCredentials needs, final ToolRepository repository) {
        final String named = repository.credential();
        final CredentialNeed need;
        try {
            need = of(repository.url());
        } catch (CredentialException ex) {
            return named == null
                    ? new Resolved(repository, null, null)
                    : new Resolved(
                            repository,
                            null,
                            "the address of "
                                    + repository.name()
                                    + " is none a credential is recorded at; credential '"
                                    + named
                                    + "' cannot read it");
        }
        final Credential found;
        try {
            found =
                    named == null
                            ? needs.answerKinds(need, KINDS)
                            : needs.named(named, need, KINDS);
        } catch (NoCredential none) {
            if (named == null) {
                return new Resolved(repository, null, null);
            }
            return new Resolved(
                    repository,
                    null,
                    needs.holds(named)
                            ? "credential '" + named + "' does not fit " + need.words()
                            : "no credential '"
                                    + named
                                    + "' is declared: store one for "
                                    + need.instance().prefix()
                                    + " with 'porelo credentials declare'");
        } catch (CredentialRefusal ex) {
            return new Resolved(repository, null, String.valueOf(ex.getMessage()));
        }
        if (!sameOrigin(found, need)) {
            // Answered for its host on any port: not for this one.
            return named == null
                    ? new Resolved(repository, null, null)
                    : new Resolved(
                            repository,
                            null,
                            "credential '" + named + "' does not fit " + need.words());
        }
        if (found.expiredAt(Instant.now())) {
            return new Resolved(repository, null, "credential '" + found.id() + "' has expired");
        }
        final String unfit = unfit(found);
        if (unfit != null) {
            return new Resolved(repository, null, "the credential '" + found.id() + "' " + unfit);
        }
        return new Resolved(repository, found, null);
    }

    /**
     * Finds the credential a broker reads a repository with, given its id: the record must be one
     * the repository's address and path lie under, which is what keeps a credential from ever being
     * sent beyond the prefix it was recorded for.
     *
     * @param needs Where the credentials are read from.
     * @param id The credential's id.
     * @param prefix The repository's address, the prefix every request goes under.
     * @return The credential; no secret has been read.
     * @throws CredentialException When the address is none a credential can be recorded at.
     * @throws NoCredential When none has that id, or it does not answer the need.
     */
    public static Credential named(
            final NeedCredentials needs, final String id, final String prefix) {
        final CredentialNeed need = of(prefix);
        final Credential found = needs.named(id, need, KINDS);
        if (!sameOrigin(found, need)) {
            throw new NoCredential(need);
        }
        return found;
    }
}
