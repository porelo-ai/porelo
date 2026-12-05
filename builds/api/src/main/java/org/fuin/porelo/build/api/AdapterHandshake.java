package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;

/**
 * Porelo's first question to a started forge adapter: its describe, checked against the contracts
 * Porelo speaks and against the adapter it was started as, before anything else is asked.
 */
final class AdapterHandshake {

    private AdapterHandshake() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Asks the describe and refuses an adapter Porelo cannot use, naming it.
     *
     * @param client The started adapter's connection.
     * @param executable The adapter's executable, for the message.
     * @param adapter The adapter's name it was found under.
     * @param service The service the caller needs of it.
     * @param readyLimit How long it may take.
     * @return The checked describe.
     * @throws BuildReaderException When it does not answer, answers no describe, describes another
     *     adapter or lacks the service; caused by an {@link AdapterRefused} when the describe
     *     itself is refused.
     */
    static AdapterDescription describe(
            final VarlinkClient client,
            final Path executable,
            final String adapter,
            final String service,
            final Duration readyLimit) {
        final Map<String, Object> answer;
        try {
            answer = client.call(AdapterProtocol.DESCRIBE, Map.of(), readyLimit);
        } catch (VarlinkTimeoutException ex) {
            throw new BuildReaderException(
                    executable + " did not answer within " + AdapterProcess.seconds(readyLimit),
                    ex);
        } catch (VarlinkException ex) {
            if (!"org.varlink.service.MethodNotFound".equals(ex.getErrorName())
                    && !"org.varlink.service.InterfaceNotFound".equals(ex.getErrorName())) {
                throw ex;
            }
            throw new BuildReaderException(
                    executable
                            + " speaks "
                            + AdapterProcess.interfaces(client, "org.fuin.porelo.", readyLimit)
                            + " and no "
                            + AdapterProtocol.INTERFACE
                            + ". Install the adapter's version that goes with this Porelo.");
        }
        final AdapterDescription description;
        try {
            description =
                    AdapterDescription.parse(answer, executable.toString())
                            .checkedFor(service, ForgeContracts.KNOWN);
        } catch (AdapterRefused ex) {
            throw new BuildReaderException(ex.getMessage() + " (" + executable + ")", ex);
        }
        if (!adapter.equals(description.adapter())) {
            throw new BuildReaderException(
                    executable
                            + " is the adapter '"
                            + description.adapter()
                            + "', not '"
                            + adapter
                            + "'");
        }
        if (description.service(service).isEmpty()) {
            throw new BuildReaderException(
                    "The adapter "
                            + adapter
                            + " offers no "
                            + service
                            + " service ("
                            + executable
                            + ")");
        }
        try {
            // Every call lends the token, so a service that takes no token is not one Porelo can
            // use; refused here, before any token is read or sent.
            description.requireTakes(service, "token");
        } catch (AdapterRefused ex) {
            throw new BuildReaderException(ex.getMessage() + " (" + executable + ")", ex);
        }
        return description;
    }
}
