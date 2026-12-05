package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link AdminProtocol#INTERFACE}: one forge adapter executable, found as {@link
 * InstalledBuildReader#find} finds it, started on an owner-only socket, handshaken for its
 * administration service, and asked.
 *
 * <p>An adapter that will not start, serves no administration, or writes for another forge than the
 * one asked for is refused here before anything is asked of it. A write whose answer never came is
 * {@link ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN}, never sent again here.
 *
 * <p>One caller at a time: a question and its answer share one connection.
 */
public final class InstalledAdminWriter implements AutoCloseable {

    private static final String SERVICE = ForgeContracts.ADMIN.name();

    private final Path executable;

    private final String forge;

    private final AdapterProcess process;

    private volatile @Nullable AdapterDescription description;

    /**
     * Starts an adapter and completes its handshake.
     *
     * @param executable The adapter.
     * @param forge The forge it must write to.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When it does not start, serves no administration, speaks another
     *     version of it, or writes for another forge.
     */
    public InstalledAdminWriter(
            final Path executable,
            final String forge,
            final Path socket,
            final LimitFactors limits) {
        this.executable = executable;
        this.forge = forge;
        final Duration ready = InstalledBuildReader.readyLimit(limits);
        this.process =
                new AdapterProcess(
                        executable,
                        socket,
                        limits,
                        client ->
                                this.description =
                                        AdapterHandshake.describe(
                                                client, executable, forge, SERVICE, ready));
    }

    /**
     * Returns the adapter's describe, as it answered at its last start.
     *
     * @return The checked describe.
     */
    public AdapterDescription description() {
        return java.util.Objects.requireNonNull(description, "described at its start");
    }

    /**
     * Creates a repository in an organization, empty and private as asked, or answers the one
     * already there.
     *
     * @param access The forge's API and the token, lent for this call.
     * @param organization The organization's name.
     * @param name The repository's name.
     * @param isPrivate Whether only those it is shared with may see it.
     * @return Its https address, and whether this call created it.
     * @throws FunctionNotSupported When the adapter does not serve {@code repository-create};
     *     nothing is sent.
     * @throws ForgeAdminRefused When the forge would not create it, or its outcome is unknown.
     * @throws BuildReaderException When the adapter failed, or answered no repository's address.
     */
    public RepositoryCreated createRepository(
            final ForgeAccess access,
            final String organization,
            final String name,
            final boolean isPrivate) {
        description().requireServes(SERVICE, "repository-create");
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", access.api());
        parameters.put("token", access.token());
        parameters.put("organization", organization);
        parameters.put("name", name);
        parameters.put("private", Boolean.valueOf(isPrivate));
        final Map<String, Object> answer;
        try {
            answer = process.call(AdminProtocol.CREATE_REPOSITORY, parameters);
        } catch (VarlinkTimeoutException ex) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        } catch (VarlinkException ex) {
            if (ex.getErrorName() == null) {
                // The connection broke with the request out: whether it was made is unknown.
                throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
            }
            throw refusal(ex, access.token());
        }
        if (!(answer.get("url") instanceof String url)
                || !AdapterText.isRepository(url)
                || !(answer.get("created") instanceof Boolean created)) {
            throw new BuildReaderException(
                    executable + " answered a repository without its address");
        }
        return new RepositoryCreated(url, created.booleanValue());
    }

    @Override
    public void close() {
        process.close();
    }

    /**
     * A contract error as the refusal it names; anything else is the adapter's own fault, its text
     * scrubbed of the lent token and bounded, and the error not chained.
     */
    private RuntimeException refusal(final VarlinkException ex, final String token) {
        final Map<String, Object> said = ex.getParameters() == null ? Map.of() : ex.getParameters();
        if (AdminProtocol.NOT_SUPPORTED.equals(ex.getErrorName())) {
            return new FunctionNotSupported(
                    forge, SERVICE, AdapterText.shown(said.get("function"), token));
        }
        final ForgeAdminRefused.Reason reason = ForgeAdminRefused.Reason.of(ex.getErrorName());
        if (reason == ForgeAdminRefused.Reason.RATE_LIMITED) {
            try {
                return ForgeAdminRefused.rateLimited(InstalledBuildReader.retryAfter(said));
            } catch (BuildReaderException malformed) {
                return new BuildReaderException(
                        executable + " answered RateLimited out of its shape");
            }
        }
        if (reason != null) {
            return new ForgeAdminRefused(reason);
        }
        return new BuildReaderException(
                executable
                        + " failed: "
                        + AdapterText.shown(ex.getErrorName() + " " + said, token));
    }
}
