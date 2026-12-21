package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.CertifyRequest;
import org.fuin.porelo.app.task.KeyStock;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * Registers and answers the methods of a task's certificates: whose task signed a service's
 * request, the certificate a waiting start is given, and the key stock.
 *
 * <p>The methods of a key stock: task keys the person certified ahead for one purpose, {@code
 * KeyStock}, {@code CertifyStock}, {@code EndStock} and {@code StockLeft}.
 *
 * <p>All four are the person's own, so none is offered to a task's endpoint or to an MCP client:
 * the contract marks each {@code x-mcp: false} and {@link McpMethods#NEVER} names them.
 */
final class TaskCertificatesMethods {

    private TaskCertificatesMethods() {}

    /**
     * Answers whose task signed a service's request, judged by {@link
     * org.fuin.porelo.app.task.TaskSignatureCheck}.
     *
     * @param context The machine.
     * @param request The call's.
     * @return The principal, its project and its task.
     */
    static Map<String, Object> verifySignature(
            final PoreloContext context,
            final org.fuin.porelo.app.task.VerifySignatureRequest request) {
        final String project = request.project();
        final String service = request.service();
        if (!org.fuin.porelo.core.project.McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "service"));
        }
        if (!org.fuin.porelo.app.task.TaskSignatureCheck.isProject(project)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "project"));
        }
        // Where the project's file is here, its list decides; where there is none (a service's
        // machine need not hold a clone), the namespace already binds the service, since SignFor
        // signs only for a service the project lists, and the check below judges as always. A file
        // that is found but cannot be read is no absence: nothing is known, so nothing is judged.
        java.util.@org.jspecify.annotations.Nullable List<String> listed = null;
        final java.nio.file.Path file =
                org.fuin.porelo.app.model.ProjectSource.resolve(context, project).file();
        if (file != null) {
            try {
                listed =
                        org.fuin.porelo.core.project.file.ProjectReader.endpoint(
                                        org.fuin.porelo.app.model.ProjectSource.require(
                                                context, project))
                                .map(org.fuin.porelo.core.project.McpEndpoint::signed)
                                .orElse(java.util.List.of());
            } catch (org.fuin.porelo.core.project.ProjectException unreadable) {
                throw new VarlinkException(
                        INTERFACE + ".CheckImpossible",
                        Map.of(
                                "reason",
                                org.fuin.porelo.app.task.TaskSignatureCheck.Cannot
                                        .LISTING_UNREADABLE
                                        .word(),
                                "detail",
                                "the project file " + file + " cannot be read"));
            }
        }
        if (listed != null && !listed.contains(service)) {
            throw new VarlinkException(INTERFACE + ".ServiceNotSigned", Map.of("service", service));
        }
        try {
            final org.fuin.porelo.app.task.TaskSignatureCheck.Answer signed =
                    org.fuin.porelo.app.task.TaskSignatureCheck.check(
                            context,
                            service,
                            project,
                            base64(request.bytes(), "bytes"),
                            base64(request.signature(), "signature"));
            return Map.of(
                    "principal", signed.principal(),
                    "project", signed.project(),
                    "task", signed.task());
        } catch (org.fuin.porelo.app.task.TaskSignatureCheck.Refused refused) {
            throw new VarlinkException(
                    INTERFACE + ".SignatureRefused",
                    Map.of(
                            "reason",
                            refused.reason().word(),
                            "detail",
                            Objects.requireNonNull(refused.getMessage())));
        } catch (org.fuin.porelo.app.task.TaskSignatureCheck.Impossible impossible) {
            throw new VarlinkException(
                    INTERFACE + ".CheckImpossible",
                    Map.of(
                            "reason",
                            impossible.reason().word(),
                            "detail",
                            Objects.requireNonNull(impossible.getMessage())));
        }
    }

    /** A field's bytes, in base64 or base64url, with its padding or without. */
    static byte[] base64(final String value, final String name) {
        try {
            return java.util.Base64.getUrlDecoder()
                    .decode(value.replace('+', '-').replace('/', '_'));
        } catch (IllegalArgumentException notBase64) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
    }

    /** Answers a waiting start, on a connection of its own: its first is streaming. */
    static Map<String, Object> certified(
            final org.fuin.porelo.app.task.CertificateWaits waits, final CertifyRequest request) {
        final String start = request.start();
        try {
            // An empty refusal still ends the start: only the absent parameter is no answer.
            if (!waits.answer(start, request.certificate(), request.refused())) {
                throw new VarlinkException(INTERFACE + ".NoSuchStart", Map.of("start", start));
            }
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(INTERFACE + ".Failed", Map.of("message", ex.getMessage()));
        }
        return Map.of();
    }

    /**
     * Registers this function's methods.
     *
     * @param server The server.
     * @param context The machine.
     * @param certificates The server's one set of certificate waits, the one its starts wait in.
     */
    static void register(
            final VarlinkServer server,
            final PoreloContext context,
            final org.fuin.porelo.app.task.CertificateWaits certificates) {
        TypedMethods.register(
                server,
                TaskRequests.VERIFY_SIGNATURE,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(verifySignature(context, request)));

        TypedMethods.register(
                server,
                TaskRequests.CERTIFY,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(certified(certificates, request)));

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
                                                            request.keyRelease(),
                                                            (int) request.count(),
                                                            request.validUntil());
                                            final List<Map<String, Object>> wanted =
                                                    wants.wanted().stream()
                                                            .map(TaskCertificatesMethods::row)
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
                                                        left(
                                                                stock.left(
                                                                        request.project(),
                                                                        request.purpose()))))));
    }

    /**
     * The keys {@code StockLeft} answers, each with its release, absent for a key certified before
     * releases; a key whose certificate or release does not read starts nothing and is not among
     * them.
     */
    static List<Map<String, Object>> left(final List<KeyStock.Left> left) {
        final List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (final KeyStock.Left each : left) {
            if (each.cover() instanceof KeyStock.Cover.Unreadable) {
                continue;
            }
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", each.name());
            row.put("until", each.until().toString());
            if (each.cover() instanceof KeyStock.Cover.Released released) {
                final Map<String, Object> release = new LinkedHashMap<>();
                release.put("work", released.release().work());
                release.put("repositories", released.release().repositories());
                release.put("wholeProject", released.release().projectReads());
                row.put("release", release);
            }
            rows.add(row);
        }
        return rows;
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
