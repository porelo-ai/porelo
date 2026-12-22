package org.fuin.porelo.app.organization;

import java.net.URI;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.RepositoryCreated;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * Makes a project's repository through the forge's adapter, which makes it private and empty: the
 * first signed commit is Porelo's, and an initial commit nobody signed would stand before it.
 *
 * <p>The address the adapter answers must be the repository asked for at the forge before anything
 * is pushed there, and no word of the adapter's reaches a message.
 */
public final class ForgeRepositoryMaker {

    private final String adapter;

    private final Supplier<InstalledAdminWriter> adapters;

    /**
     * Constructor.
     *
     * @param adapter The name of the forge's adapter, for messages.
     * @param adapters Starts the adapter for one call; the caller closes it.
     */
    ForgeRepositoryMaker(final String adapter, final Supplier<InstalledAdminWriter> adapters) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        this.adapters = Objects.requireNonNull(adapters, "adapters");
    }

    /**
     * Makes the repository.
     *
     * @param forge The forge, {@code https://host[:port]}.
     * @param access The forge's instance and the person's admin token, sent to it alone.
     * @param organisation The owner on the forge.
     * @param name The repository's name.
     * @throws Refused When the forge refused, by what it refused, or holds a repository of that
     *     name already; what the forge or the adapter said is not repeated.
     */
    void make(
            final URI forge,
            final ForgeAccess access,
            final String organisation,
            final String name) {
        if (!ReviewAddress.isLendable(access.api())) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "no token is lent to the forge's address; nothing was asked of the forge",
                    null);
        }
        final InstalledAdminWriter started;
        try {
            started = adapters.get();
        } catch (BuildReaderException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the forge adapter "
                            + adapter
                            + " could not be started or makes no repositories; nothing was asked"
                            + " of the forge",
                    null);
        }
        final RepositoryCreated made;
        try (InstalledAdminWriter writer = started) {
            made = writer.createRepository(access, organisation, name, true);
        } catch (ForgeAdminRefused ex) {
            throw refused(ex.reason());
        } catch (LendingRefused ex) {
            final Refused refused =
                    new Refused(Refused.CANNOT_SAY, String.valueOf(ex.getMessage()), null);
            refused.initCause(ex);
            throw refused;
        } catch (FunctionNotSupported ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the forge adapter "
                            + adapter
                            + " does not serve repository-create; install one that does",
                    null);
        } catch (BuildReaderException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the forge adapter "
                            + adapter
                            + " failed or answered in words Porelo cannot read, and may have made"
                            + " the repository: ask again with the same --id",
                    null);
        }
        if (!at(made.url(), forge, organisation, name)) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the forge adapter "
                            + adapter
                            + " answered another repository than "
                            + organisation
                            + "/"
                            + name
                            + "; nothing is pushed there",
                    null);
        }
        if (!made.created()) {
            throw new Refused(
                    Refused.EXISTS,
                    "the forge already holds a repository "
                            + organisation
                            + "/"
                            + name
                            + "; choose another name",
                    null);
        }
    }

    /** Whether the answered address is the repository asked for, at the forge asked. */
    static boolean at(
            final String url, final URI forge, final String organisation, final String name) {
        final URI uri;
        try {
            uri = new URI(url);
        } catch (java.net.URISyntaxException ex) {
            return false;
        }
        final String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        final String expected = "/" + organisation + "/" + name;
        // Forges compare owner and repository names without regard to case.
        return "https".equals(uri.getScheme())
                && uri.getRawUserInfo() == null
                && uri.getHost() != null
                && uri.getHost().equalsIgnoreCase(forge.getHost())
                && ForgeCardProposals.port(uri) == ForgeCardProposals.port(forge)
                && (path.equalsIgnoreCase(expected) || path.equalsIgnoreCase(expected + ".git"))
                && uri.getRawQuery() == null
                && uri.getRawFragment() == null;
    }

    private static Refused refused(final ForgeAdminRefused.Reason reason) {
        return switch (reason) {
            case CREDENTIAL_REFUSED, NO_SUCH_ORGANIZATION ->
                    new Refused(
                            Refused.NOT_ALLOWED,
                            "the forge does not let your token make a repository there",
                            null);
            case RATE_LIMITED ->
                    new Refused(
                            Refused.CANNOT_SAY,
                            "the forge limits how often it is asked and did not make the"
                                    + " repository: ask again later with the same --id",
                            null);
            case WRITE_OUTCOME_UNKNOWN, UNREACHABLE, NO_SUCH_REPOSITORY ->
                    new Refused(
                            Refused.CANNOT_SAY,
                            "the forge did not answer, and may have made the repository: ask"
                                    + " again with the same --id",
                            null);
        };
    }
}
