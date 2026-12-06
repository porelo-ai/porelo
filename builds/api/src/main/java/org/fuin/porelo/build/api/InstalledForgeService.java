package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * One forge adapter executable as Porelo runs it for one service beyond the build: started on an
 * owner-only socket, handshaken for that service, asked, and started again at the next question
 * once its process has ended.
 *
 * <p>The directory and the administration clients share what is the same for both: the start, the
 * lent token that travels only in a call's parameters, and the way an adapter's failure is told
 * without the token. One caller at a time: a question and its answer share one connection.
 */
abstract class InstalledForgeService implements AutoCloseable {

    private final Path executable;

    private final String forge;

    private final String service;

    private final AdapterProcess process;

    private volatile @Nullable AdapterDescription description;

    /**
     * Starts an adapter and completes its handshake for a service.
     *
     * @param executable The adapter.
     * @param forge The forge it must read.
     * @param service The service's name.
     * @param socket Where it creates its socket; owner-only.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When it does not start, serves no such service, or reads another
     *     forge.
     */
    InstalledForgeService(
            final Path executable,
            final String forge,
            final String service,
            final Path socket,
            final LimitFactors limits) {
        this.executable = executable;
        this.forge = forge;
        this.service = service;
        final Duration ready = InstalledBuildReader.readyLimit(limits);
        this.process =
                new AdapterProcess(
                        executable,
                        socket,
                        limits,
                        client ->
                                this.description =
                                        AdapterHandshake.describe(
                                                client, executable, forge, service, ready));
    }

    /**
     * Returns the adapter's describe, as it answered at its last start.
     *
     * @return The checked describe.
     */
    public final AdapterDescription description() {
        return java.util.Objects.requireNonNull(description, "described at its start");
    }

    /**
     * Tells whether the adapter serves a function of the service.
     *
     * @param function The function, as the contract spells it.
     * @return Whether its describe names it.
     */
    public final boolean serves(final String function) {
        return description().serves(service, function);
    }

    /**
     * Returns the forge the adapter reads.
     *
     * @return Its name.
     */
    public final String forge() {
        return forge;
    }

    @Override
    public final void close() {
        process.close();
    }

    /** The parameters every call that lends a token starts with. */
    static Map<String, Object> parameters(final String api, final @Nullable String token) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", api);
        if (token != null) {
            parameters.put("token", token);
        }
        return parameters;
    }

    /** Requires the describe to name a function; nothing is sent otherwise. */
    final void requireServes(final String function) {
        description().requireServes(service, function);
    }

    /**
     * Asks once. A write is sent once: a call cut off, or a connection broken with the request out,
     * is {@code unknown} to the caller through {@link #outcomeUnknown}.
     *
     * @param method The method.
     * @param parameters Its parameters.
     * @param token The lent token, to keep it out of any message, or {@code null}.
     * @param write Whether the call changes the forge.
     * @return The answer.
     */
    final Map<String, Object> call(
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write) {
        try {
            return process.call(method, parameters);
        } catch (VarlinkTimeoutException ex) {
            if (write) {
                throw outcomeUnknown();
            }
            throw new BuildReaderException(
                    executable
                            + " did not answer within "
                            + AdapterProcess.seconds(process.callLimit()),
                    ex);
        } catch (VarlinkException ex) {
            if (write && ex.getErrorName() == null) {
                throw outcomeUnknown();
            }
            throw refusal(ex, token);
        }
    }

    /** What a write whose answer never came is called. */
    abstract RuntimeException outcomeUnknown();

    /**
     * Returns the contract's refusal for an error the adapter answered, or {@code null} when the
     * error is none of the contract's; text it carries on is without the token lent for the call.
     * It throws {@link BuildReaderException} for an error out of its shape.
     */
    abstract @Nullable RuntimeException contractRefusal(
            String errorName, Map<String, Object> said, @Nullable String token);

    private RuntimeException refusal(final VarlinkException ex, final @Nullable String token) {
        final Map<String, Object> said = ex.getParameters() == null ? Map.of() : ex.getParameters();
        final String name = ex.getErrorName();
        if (name != null) {
            if (name.endsWith("." + org.fuin.porelo.wire.adapter.FunctionNotSupported.ERROR)) {
                return new org.fuin.porelo.wire.adapter.FunctionNotSupported(
                        forge, service, AdapterText.shown(said.get("function"), token));
            }
            try {
                final RuntimeException refused = contractRefusal(name, said, token);
                if (refused != null) {
                    return refused;
                }
            } catch (BuildReaderException malformed) {
                return new BuildReaderException(
                        executable
                                + " answered "
                                + name
                                + " out of its shape: "
                                + malformed.getMessage());
            }
        }
        return new BuildReaderException(
                executable
                        + " failed: "
                        + AdapterText.shown(
                                name == null ? ex.getMessage() : name + " " + said, token));
    }
}
