package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.ServiceContract;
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
     * Asks the describe and refuses an adapter Porelo cannot use, naming it. A service that names
     * no credential kind is taken: whether a call may lend a token is asked when it is made.
     *
     * @param client The started adapter's connection.
     * @param executable The adapter's executable, for the message.
     * @param adapter The adapter's name it was found under.
     * @param service The service the caller needs of it.
     * @param readyLimit How long it may take.
     * @param known The contracts the caller holds the service to.
     * @return The checked describe.
     * @throws BuildReaderException When it does not answer, answers no describe, describes another
     *     adapter or lacks the service; caused by an {@link AdapterRefused} when the describe
     *     itself is refused.
     */
    static AdapterDescription named(
            final VarlinkClient client,
            final Path executable,
            final String adapter,
            final String service,
            final Duration readyLimit,
            final List<ServiceContract> known) {
        final Map<String, Object> answer;
        try {
            answer = client.call(AdapterProtocol.DESCRIBE, Map.of(), readyLimit);
        } catch (VarlinkTimeoutException ex) {
            throw new BuildReaderException(
                    executable + " did not answer within " + AdapterProcess.seconds(readyLimit),
                    ex);
        } catch (VarlinkException ex) {
            // The catalog described this executable before it was started, so this answer means
            // the file changed since; the message says to install the matching version.
            if (!"org.varlink.service.MethodNotFound".equals(ex.getErrorName())
                    && !"org.varlink.service.InterfaceNotFound".equals(ex.getErrorName())) {
                throw ex;
            }
            throw new BuildReaderException(
                    executable
                            + " does not serve "
                            + AdapterProtocol.INTERFACE
                            + ". Install the adapter's version that goes with this Porelo.");
        }
        final AdapterDescription description;
        try {
            description =
                    AdapterDescription.parse(answer, executable.toString())
                            .checkedFor(service, known);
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
        return description;
    }
}
