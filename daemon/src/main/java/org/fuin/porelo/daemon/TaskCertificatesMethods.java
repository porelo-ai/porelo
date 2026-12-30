package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.CertificateWaits;
import org.fuin.porelo.app.task.KeyStock;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.contracts.daemon.common.CheckImpossible;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchProject;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.taskcertificates.CertifyAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.CertifyRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.CertifyStockAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.CertifyStockRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.EndStockAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.EndStockRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.KeyStockAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.KeyStockRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.NoSuchStart;
import org.fuin.porelo.contracts.daemon.taskcertificates.Operation;
import org.fuin.porelo.contracts.daemon.taskcertificates.ServiceNotSigned;
import org.fuin.porelo.contracts.daemon.taskcertificates.SignForAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.SignForRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.SignatureRefused;
import org.fuin.porelo.contracts.daemon.taskcertificates.StockCertificateRefused;
import org.fuin.porelo.contracts.daemon.taskcertificates.StockKey;
import org.fuin.porelo.contracts.daemon.taskcertificates.StockLeftAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.StockLeftKey;
import org.fuin.porelo.contracts.daemon.taskcertificates.StockLeftRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.StockRelease;
import org.fuin.porelo.contracts.daemon.taskcertificates.TaskCertificatesRoutes;
import org.fuin.porelo.contracts.daemon.taskcertificates.TaskCertificatesServer;
import org.fuin.porelo.contracts.daemon.taskcertificates.ToolsGrantedAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.ToolsGrantedRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.VerifySignatureAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.VerifySignatureRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * Serves the contract of a task's certificates: whose task signed a service's request, the
 * signature a task asks for itself, the certificate a waiting start is given, and the key stock.
 *
 * <p>The calls of a key stock: task keys the person certified ahead for one purpose, {@code
 * KeyStock}, {@code CertifyStock}, {@code EndStock} and {@code StockLeft}.
 *
 * <p>All four are the person's own, so none is offered to a task's endpoint or to an MCP client:
 * the contract marks each {@code x-mcp: false} and {@link McpMethods#NEVER} names them.
 */
final class TaskCertificatesMethods implements TaskCertificatesServer {

    private final PoreloContext context;

    private final CertificateWaits waits;

    private final KeyStock stock;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param waits The server's one set of certificate waits, the one its starts wait in.
     */
    TaskCertificatesMethods(final PoreloContext context, final CertificateWaits waits) {
        this.context = context;
        this.waits = waits;
        this.stock = KeyStock.of(context);
    }

    /**
     * Adds this contract to a socket's.
     *
     * @param contracts The socket's contracts.
     * @param server What serves it.
     */
    static void add(final DaemonContracts contracts, final TaskCertificatesMethods server) {
        contracts.<Operation>add(
                guard ->
                        TaskCertificatesRoutes.of(server, TaskCertificatesMethods::allowed, guard));
    }

    /** Whom each call answers. */
    private static Allowed allowed(final Operation operation) {
        return switch (operation) {
            case SIGN_FOR, TOOLS_GRANTED -> Allowed.TASK;
            case CERTIFY, CERTIFY_STOCK, END_STOCK, KEY_STOCK, STOCK_LEFT, VERIFY_SIGNATURE ->
                    Allowed.OWNER;
        };
    }

    /** {@inheritDoc} Judged by {@link TaskSignatureCheck}. */
    @Override
    public VerifySignatureAnswer verifySignature(final Call<VerifySignatureRequest> call) {
        final VerifySignatureRequest request = call.request();
        final String project = request.project();
        final String service = serviceNamed(request.service());
        if (!TaskSignatureCheck.isProject(project)) {
            throw new InvalidParameter("project");
        }
        final McpEndpoint file = listing(project, service);
        final byte[] bytes = base64(request.bytes(), "bytes");
        final byte[] signature = base64(request.signature(), "signature");
        final ServiceGrants.Asked asked = ServiceGrants.asked(request);
        try {
            final TaskSignatureCheck.Answer signed =
                    TaskSignatureCheck.check(context, service, project, bytes, signature);
            // Only now: a request nobody signed is told nothing of a grant.
            ServiceGrants.require(context, service, signed, file, asked);
            return VerifySignatureAnswer.builder()
                    .principal(signed.principal())
                    .project(signed.project())
                    .task(signed.task())
                    .build();
        } catch (final TaskSignatureCheck.Refused refused) {
            throw new SignatureRefused(
                    refused.reason().word(), Objects.requireNonNull(refused.getMessage()));
        } catch (final TaskSignatureCheck.Impossible impossible) {
            throw new CheckImpossible(
                    impossible.reason().word(), Objects.requireNonNull(impossible.getMessage()));
        }
    }

    /**
     * The project's file, which lists the service, or {@code null} where no file of it is here.
     *
     * <p>Where the project's file is here, its list decides; where there is none (a service's
     * machine need not hold a clone), the namespace already binds the service, since SignFor signs
     * only for a service the project lists, and the check judges as always. A file that is found
     * but cannot be read is no absence: nothing is known, so nothing is judged.
     */
    private @Nullable McpEndpoint listing(final String project, final String service) {
        final Path file = ProjectSource.resolve(context, project).file();
        if (file == null) {
            return null;
        }
        try {
            return ProjectReader.endpoint(ProjectSource.require(context, project))
                    .filter(endpoint -> endpoint.signsFor(service))
                    .orElseThrow(() -> new ServiceNotSigned(service));
        } catch (final ProjectException unreadable) {
            throw new CheckImpossible(
                    TaskSignatureCheck.Cannot.LISTING_UNREADABLE.word(),
                    "the project file " + file + " cannot be read");
        }
    }

    private static String serviceNamed(final String service) {
        if (!McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new InvalidParameter("service");
        }
        return service;
    }

    /** A field's bytes, in base64 or base64url, with its padding or without. */
    static byte[] base64(final String value, final String name) {
        try {
            return Base64.getUrlDecoder().decode(value.replace('+', '-').replace('/', '_'));
        } catch (final IllegalArgumentException notBase64) {
            throw new InvalidParameter(name);
        }
    }

    /** {@inheritDoc} As the task its socket established for the call. */
    @Override
    public SignForAnswer signFor(final Call<SignForRequest> call) {
        return ServiceSignature.sign(context, call);
    }

    /** {@inheritDoc} For the task its socket established for the call. */
    @Override
    public ToolsGrantedAnswer toolsGranted(final Call<ToolsGrantedRequest> call) {
        return ServiceGrants.granted(context, call, this::listing);
    }

    /** {@inheritDoc} On a connection of its own: the waiting start's is streaming. */
    @Override
    public CertifyAnswer certify(final Call<CertifyRequest> call) {
        final CertifyRequest request = call.request();
        try {
            // An empty refusal still ends the start: only the absent parameter is no answer.
            if (!waits.answer(request.start(), request.certificate(), request.refused())) {
                throw new NoSuchStart(request.start());
            }
        } catch (final IllegalArgumentException ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        }
        return CertifyAnswer.builder().build();
    }

    @Override
    public KeyStockAnswer keyStock(final Call<KeyStockRequest> call) {
        final KeyStockRequest request = call.request();
        return refusing(
                () -> {
                    final int count = TaskCallChecks.whole("count", request.count());
                    final Instant until = KeyStock.until(request.until());
                    final StockRelease release = request.release();
                    final KeyStock.Wants wants =
                            stock.keyStock(
                                    request.project(),
                                    request.purpose(),
                                    KeyStock.release(
                                            request.project(),
                                            request.purpose(),
                                            release.work(),
                                            release.repositories(),
                                            release.wholeProject()),
                                    count,
                                    until);
                    return KeyStockAnswer.builder()
                            .wanted(
                                    wants.pending().stream()
                                            .map(TaskCertificatesMethods::wanted)
                                            .toList())
                            .left(wants.left())
                            .certifiers(wants.certifiers())
                            .build();
                });
    }

    /** A key as the contract says it: with its own end, which an earlier call may have chosen. */
    static StockKey wanted(final KeyStock.Pending pending) {
        final KeyStock.Wanted wanted = pending.wanted();
        return StockKey.builder()
                .name(wanted.name())
                .principal(wanted.principal())
                .key(wanted.key())
                .key_id(wanted.keyId())
                .until(pending.until().toString())
                .build();
    }

    @Override
    public CertifyStockAnswer certifyStock(final Call<CertifyStockRequest> call) {
        final CertifyStockRequest request = call.request();
        if (request.certificates().size() > KeyStock.COUNT_MOST) {
            throw new InvalidParameter("certificates");
        }
        return refusing(
                () ->
                        CertifyStockAnswer.builder()
                                .left(
                                        stock.certify(
                                                request.project(),
                                                request.purpose(),
                                                request.certificates()))
                                .build());
    }

    @Override
    public EndStockAnswer endStock(final Call<EndStockRequest> call) {
        final EndStockRequest request = call.request();
        return refusing(
                () -> {
                    stock.end(request.project(), request.purpose());
                    return EndStockAnswer.builder().build();
                });
    }

    @Override
    public StockLeftAnswer stockLeft(final Call<StockLeftRequest> call) {
        final StockLeftRequest request = call.request();
        return refusing(
                () ->
                        StockLeftAnswer.builder()
                                .left(left(stock.left(request.project(), request.purpose())))
                                .build());
    }

    /**
     * The keys {@code StockLeft} answers, each with its release, absent for a key certified before
     * releases; a key whose certificate or release does not read starts nothing and is not among
     * them.
     */
    static List<StockLeftKey> left(final List<KeyStock.Left> left) {
        final List<StockLeftKey> keys = new ArrayList<>();
        for (final KeyStock.Left each : left) {
            if (each.cover() instanceof KeyStock.Cover.Unreadable) {
                continue;
            }
            final StockLeftKey.Builder key =
                    StockLeftKey.builder().name(each.name()).until(each.until().toString());
            if (each.cover() instanceof KeyStock.Cover.Released released) {
                key.release(
                        StockRelease.builder()
                                .work(released.release().work())
                                .repositories(released.release().repositories())
                                .wholeProject(released.release().projectReads())
                                .build());
            }
            keys.add(key.build());
        }
        return keys;
    }

    /** Answers what a stock refuses as the contract's errors. */
    private static <A> A refusing(final Supplier<A> call) {
        try {
            return call.get();
        } catch (final KeyStock.BadParameter ex) {
            throw new InvalidParameter(ex.parameter());
        } catch (final KeyStock.VaultLocked ex) {
            throw new VaultLocked();
        } catch (final KeyStock.NoSuchProject ex) {
            throw new NoSuchProject(ex.project());
        } catch (final KeyStock.CertificateRefused ex) {
            throw new StockCertificateRefused(ex.name(), ex.reason());
        }
    }
}
