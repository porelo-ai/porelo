package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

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
        TypedMethods.register(
                server,
                TaskRequests.KEY_STOCK,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                refusing(
                                        () -> {
                                            final KeyStock.Wants wants =
                                                    stock.keyStock(
                                                            request.project(),
                                                            request.purpose(),
                                                            (int) request.count(),
                                                            request.validUntil());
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
        TypedMethods.register(
                server,
                TaskRequests.CERTIFY_STOCK,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                refusing(
                                        () ->
                                                Map.of(
                                                        "left",
                                                        stock.certify(
                                                                request.project(),
                                                                request.purpose(),
                                                                request.certificates())))));
        TypedMethods.register(
                server,
                TaskRequests.END_STOCK,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                refusing(
                                        () -> {
                                            stock.end(request.project(), request.purpose());
                                            return Map.of();
                                        })));
        TypedMethods.register(
                server,
                TaskRequests.STOCK_LEFT,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                refusing(
                                        () ->
                                                Map.of(
                                                        "left",
                                                        stock
                                                                .left(
                                                                        request.project(),
                                                                        request.purpose())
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
}
