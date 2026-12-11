package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.VarlinkParameters.text;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.KeyStock;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The methods of a key stock: task keys the person certified ahead for one purpose, {@code
 * KeyStock}, {@code CertifyStock}, {@code EndStock} and {@code StockLeft}.
 *
 * <p>All four are the person's own, so none is offered to a task's endpoint or to an MCP client:
 * the contract marks each {@code x-mcp: false} and {@link McpMethods#NEVER} names them.
 */
final class KeyStockMethods {

    private KeyStockMethods() {}

    /**
     * Registers this part's methods.
     *
     * @param server The server.
     * @param context The machine.
     */
    static void register(final VarlinkServer server, final PoreloContext context) {
        final KeyStock stock = KeyStock.of(context);
        server.method(
                "KeyStock",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(
                                refusing(
                                        () -> {
                                            final KeyStock.Wants wants =
                                                    stock.keyStock(
                                                            text(parameters, "project"),
                                                            text(parameters, "purpose"),
                                                            count(parameters),
                                                            until(parameters));
                                            final List<Map<String, Object>> wanted =
                                                    wants.wanted().stream()
                                                            .map(KeyStockMethods::row)
                                                            .toList();
                                            return Map.of(
                                                    "wanted",
                                                    wanted,
                                                    "left",
                                                    wants.left(),
                                                    "certifiers",
                                                    wants.certifiers());
                                        })));
        server.method(
                "CertifyStock",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(
                                refusing(
                                        () ->
                                                Map.of(
                                                        "left",
                                                        stock.certify(
                                                                text(parameters, "project"),
                                                                text(parameters, "purpose"),
                                                                certificates(parameters))))));
        server.method(
                "EndStock",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(
                                refusing(
                                        () -> {
                                            stock.end(
                                                    text(parameters, "project"),
                                                    text(parameters, "purpose"));
                                            return Map.of();
                                        })));
        server.method(
                "StockLeft",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(
                                refusing(
                                        () ->
                                                Map.of(
                                                        "left",
                                                        stock
                                                                .left(
                                                                        text(parameters, "project"),
                                                                        text(parameters, "purpose"))
                                                                .stream()
                                                                .map(
                                                                        each ->
                                                                                Map.of(
                                                                                        "name",
                                                                                        each.name(),
                                                                                        "until",
                                                                                        each.until()
                                                                                                .toString()))
                                                                .toList()))));
    }

    private static Map<String, Object> row(final KeyStock.Wanted wanted) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", wanted.name());
        row.put("principal", wanted.principal());
        row.put("key", wanted.key());
        row.put("key_id", wanted.keyId());
        return row;
    }

    /** Answers what a stock refuses as the contract's errors. */
    private static Map<String, Object> refusing(
            final java.util.function.Supplier<Map<String, Object>> call) {
        try {
            return call.get();
        } catch (KeyStock.BadParameter ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", ex.parameter()));
        } catch (KeyStock.VaultLocked ex) {
            throw new VarlinkException(INTERFACE + ".VaultLocked", Map.of());
        } catch (KeyStock.NoSuchProject ex) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchProject", Map.of("project", ex.project()));
        } catch (KeyStock.CertificateRefused ex) {
            throw new VarlinkException(
                    INTERFACE + ".StockCertificateRefused",
                    Map.of("name", ex.name(), "reason", ex.reason()));
        }
    }

    private static int count(final Map<String, Object> parameters) {
        if (parameters.get("count") instanceof Number number
                && number.doubleValue() == number.longValue()
                && number.longValue() >= Integer.MIN_VALUE
                && number.longValue() <= Integer.MAX_VALUE) {
            return number.intValue();
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "count"));
    }

    private static Instant until(final Map<String, Object> parameters) {
        try {
            return KeyStock.until(text(parameters, "until"));
        } catch (KeyStock.BadParameter ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "until"));
        }
    }

    private static List<String> certificates(final Map<String, Object> parameters) {
        if (parameters.get("certificates") instanceof List<?> given
                && given.size() <= KeyStock.COUNT_MOST
                && given.stream().allMatch(String.class::isInstance)) {
            return given.stream().map(String.class::cast).toList();
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "certificates"));
    }
}
