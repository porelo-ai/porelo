package org.fuin.porelo.build.api;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * An adapter the tests start as an executable that offers one service Porelo does not know, {@code
 * ledger}, through {@link ExtraService}. Its name comes from {@value #NAME}, the credential kinds
 * of its service from {@value #KINDS} (empty for none), its version from {@value #VERSION}.
 *
 * <p>{@code Tally} answers whether it was lent a token; {@code Leak} fails with the lent token in
 * its text, given at the top level or inside {@code access}; {@code Count} answers with {@code
 * more}: {@code n} from 1 to {@code replies}, waiting {@code pause} milliseconds before each reply
 * after the first; {@code Echo} writes {@code lines} lines to its standard error before it answers,
 * each {@code pad} times {@code x} and {@code times} times {@code text}, the last without its line
 * end when {@code end} is false.
 */
public final class FakeLedgerAdapter implements BuildReader {

    /** The environment variable naming the adapter. */
    static final String NAME = "FAKE_LEDGER_NAME";

    /** The environment variable listing the credential kinds, separated by commas. */
    static final String KINDS = "FAKE_LEDGER_KINDS";

    /** The environment variable giving the contract's version. */
    static final String VERSION = "FAKE_LEDGER_VERSION";

    /** The ledger contract at version 1. */
    static final ServiceContract LEDGER =
            new ServiceContract(
                    "ledger",
                    "Ledger",
                    1,
                    List.of(
                            ServiceContract.Function.mandatory("tally", "Tally"),
                            ServiceContract.Function.optional("leak", "Leak")));

    private static final String IDL =
            "interface org.fuin.porelo.Ledger1\n"
                    + "method Tally(api: string, token: ?string) -> (lent: bool)\n"
                    + "method Leak(api: string, token: ?string, access: ?(token: ?string)) -> ()\n"
                    + "method Count(api: string, token: ?string, pause: int, replies: int)"
                    + " -> (n: int)\n"
                    + "method Echo(api: string, token: ?string, text: string, pad: int, times: int,"
                    + " lines: int, end: bool) -> ()\n"
                    + "error Broken(detail: string)\n";

    /** The service as an adapter's kit would register it. */
    static final ExtraService SERVICE =
            new ExtraService() {
                @Override
                public ServiceContract contract() {
                    return LEDGER;
                }

                @Override
                public String idl() {
                    return IDL;
                }

                @Override
                public void register(
                        final VarlinkServer server, final AdapterDescription description) {
                    server.method(
                            LEDGER.varlinkInterface(),
                            "Tally",
                            (parameters, replies) -> {
                                BuildServer.serving(description, LEDGER, "tally");
                                replies.last(Map.of("lent", parameters.get("token") != null));
                            });
                    server.method(
                            LEDGER.varlinkInterface(),
                            "Leak",
                            (parameters, replies) -> {
                                BuildServer.serving(description, LEDGER, "leak");
                                final Object token =
                                        parameters.get("access") instanceof Map<?, ?> access
                                                ? access.get("token")
                                                : parameters.get("token");
                                throw new VarlinkException(
                                        LEDGER.method("Broken"), Map.of("detail", "said " + token));
                            });
                    server.method(
                            LEDGER.varlinkInterface(),
                            "Count",
                            (parameters, replies) -> {
                                final long pause = ((Number) parameters.get("pause")).longValue();
                                final int last = ((Number) parameters.get("replies")).intValue();
                                if (last == 1) {
                                    replies.last(Map.of("n", 1));
                                    return;
                                }
                                replies.more(Map.of("n", 1));
                                for (int n = 2; n <= last; n++) {
                                    try {
                                        Thread.sleep(pause);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                        return;
                                    }
                                    if (n < last) {
                                        replies.more(Map.of("n", n));
                                    } else {
                                        replies.last(Map.of("n", n));
                                    }
                                }
                            });
                    server.method(
                            LEDGER.varlinkInterface(),
                            "Echo",
                            (parameters, replies) -> {
                                final String line =
                                        "x".repeat(((Number) parameters.get("pad")).intValue())
                                                + String.valueOf(parameters.get("text"))
                                                        .repeat(
                                                                ((Number) parameters.get("times"))
                                                                        .intValue());
                                final int lines = ((Number) parameters.get("lines")).intValue();
                                for (int n = 1; n <= lines; n++) {
                                    System.err.print(line);
                                    if (n < lines || Boolean.TRUE.equals(parameters.get("end"))) {
                                        System.err.println();
                                    }
                                }
                                System.err.flush();
                                replies.last(Map.of());
                            });
                }
            };

    /**
     * Runs the fake as an adapter executable.
     *
     * @param arguments As every adapter takes them.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(new FakeLedgerAdapter(), arguments, List.of(SERVICE));
    }

    @Override
    public AdapterDescription describe() {
        final String kinds = System.getenv().getOrDefault(KINDS, "token");
        final String version = System.getenv().getOrDefault(VERSION, "1");
        return AdapterDescription.of(
                System.getenv().getOrDefault(NAME, "ledger-one"),
                List.of(),
                new AdapterDescription.Service(
                        "ledger",
                        "Ledger",
                        Integer.parseInt(version),
                        List.of("tally", "leak"),
                        kinds.isEmpty() ? List.of() : List.of(kinds.split(","))));
    }

    @Override
    public String head(final Target target, final String branch) {
        throw new UnsupportedOperationException("no build service");
    }

    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        throw new UnsupportedOperationException("no build service");
    }
}
