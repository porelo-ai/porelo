package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.contracts.adapter.adapter.AdapterContract;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;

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
     * @throws CallFailedException When no whole answer came for another reason than the limit.
     * @throws BuildReaderException When it does not answer in time, answers no describe, describes
     *     another adapter or lacks the service; caused by an {@link AdapterRefused} when the
     *     describe itself is refused.
     */
    static AdapterDescription named(
            final HttpClient client,
            final Path executable,
            final String adapter,
            final String service,
            final Duration readyLimit,
            final List<Contract> known)
            throws CallFailedException {
        final AdapterDescription description;
        try {
            description =
                    AdapterHttp.describe(
                                    client, executable.toString(), AdapterHttp.within(readyLimit))
                            .checkedFor(service, known);
        } catch (AdapterRefused ex) {
            throw new BuildReaderException(ex.getMessage() + " (" + executable + ")", ex);
        } catch (CallFailedException ex) {
            if (!AdapterProcess.late(ex)) {
                throw ex;
            }
            throw new BuildReaderException(
                    executable + " did not answer within " + AdapterProcess.seconds(readyLimit),
                    ex,
                    true);
        } catch (ContractException ex) {
            // The catalog described this executable before it was started, so this answer means
            // the file changed since; the message says to install the matching version.
            if ("MethodNotFound".equals(ex.error())) {
                throw new BuildReaderException(
                        executable
                                + " does not serve "
                                + AdapterContract.CONTRACT.contract()
                                + " "
                                + AdapterContract.CONTRACT.version()
                                + ". Install the adapter's version that goes with this Porelo.");
            }
            throw new BuildReaderException(
                    executable
                            + " answered no describe: "
                            + AdapterText.shown(ex.error() + " " + ex.parameters(), null),
                    ex);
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
