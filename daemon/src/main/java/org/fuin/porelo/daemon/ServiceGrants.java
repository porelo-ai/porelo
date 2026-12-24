package org.fuin.porelo.daemon;

import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.daemon.common.CheckImpossible;
import org.fuin.porelo.contracts.daemon.common.ToolAccess;
import org.fuin.porelo.contracts.daemon.taskcertificates.Operation;
import org.fuin.porelo.contracts.daemon.taskcertificates.OperationKind;
import org.fuin.porelo.contracts.daemon.taskcertificates.RequestKind;
import org.fuin.porelo.contracts.daemon.taskcertificates.ToolNotGranted;
import org.fuin.porelo.contracts.daemon.taskcertificates.ToolOperation;
import org.fuin.porelo.contracts.daemon.taskcertificates.ToolsGrantedAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.ToolsGrantedRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.VerifySignatureRequest;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.MethodNotFound;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.vault.SshCertificate;
import org.jspecify.annotations.Nullable;

/**
 * Whether a task may call an operation of a service now: its start's recorded grant and its
 * project's file both allow it, so a file that releases less takes effect at the next call.
 */
final class ServiceGrants {

    private ServiceGrants() {}

    /** Reads a project's file at the moment of the call. */
    @FunctionalInterface
    interface Files {

        /**
         * Reads it.
         *
         * @param project The project.
         * @param service The service it must list.
         * @return It, or {@code null} where none is here.
         */
        @Nullable McpEndpoint listing(String project, String service);
    }

    /**
     * What a service asks about a request.
     *
     * @param kind What is called, or {@code null} for a request that is no operation.
     * @param name The operation, or {@code null} for sampling and for no operation.
     * @param access What the service says it does, or {@code null}.
     */
    record Asked(
            ToolRelease.@Nullable Kind kind,
            @Nullable String name,
            ToolRelease.@Nullable Access access) {}

    /**
     * Reads what a service asks.
     *
     * @param request The call.
     * @return It.
     * @throws InvalidParameter For an operation that is not named, or named where there is none.
     */
    static Asked asked(final VerifySignatureRequest request) {
        final RequestKind kind = request.kind() == null ? RequestKind.TOOL : request.kind();
        final String name = request.operation();
        if (kind == RequestKind.NONE) {
            if (name != null) {
                throw new InvalidParameter("operation");
            }
            if (request.access() != null) {
                throw new InvalidParameter("access");
            }
            return new Asked(null, null, null);
        }
        if (kind == RequestKind.SAMPLING ? name != null : name == null || name.isEmpty()) {
            throw new InvalidParameter("operation");
        }
        return new Asked(kind(kind), name, access(request.access()));
    }

    /**
     * Refuses an operation the task that signed was not granted.
     *
     * @param context The machine.
     * @param service The service.
     * @param signed Who signed, and with which key.
     * @param file The project's file as it reads now, or {@code null} where none is here.
     * @param asked The operation.
     * @throws ToolNotGranted When the grant or the file does not allow it.
     * @throws TaskSignatureCheck.Impossible When nothing here says what was granted.
     */
    static void require(
            final PoreloContext context,
            final String service,
            final TaskSignatureCheck.Answer signed,
            final @Nullable McpEndpoint file,
            final Asked asked)
            throws TaskSignatureCheck.Impossible {
        final ToolRelease.Kind kind = asked.kind();
        if (kind == null) {
            return;
        }
        if (file == null) {
            throw unknown(
                    "the file of project "
                            + signed.project()
                            + " is not on this machine, so nothing says what its tasks may call");
        }
        if (!allowed(
                recorded(context, signed), file, service, kind, asked.name(), asked.access())) {
            throw new ToolNotGranted(service, word(kind), asked.name());
        }
    }

    /**
     * Answers which of the operations asked the socket's own task may call now.
     *
     * @param context The machine.
     * @param call The call, on a task's socket and while its file's section is bound.
     * @param files Reads the project's file.
     * @return Those of them, as they were asked.
     */
    static ToolsGrantedAnswer granted(
            final PoreloContext context, final Call<ToolsGrantedRequest> call, final Files files) {
        if (!(call.caller() instanceof Caller.Task task) || !TaskGuard.ALLOWED.isBound()) {
            throw MethodNotFound.of(Operation.TOOLS_GRANTED);
        }
        final ToolsGrantedRequest request = call.request();
        final String service = request.service();
        if (!McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new InvalidParameter("service");
        }
        for (final ToolOperation each : request.operations()) {
            // Sampling is one thing, so it has no name; everything else has one.
            if ((each.name() == null) != (each.kind() == OperationKind.SAMPLING)) {
                throw new InvalidParameter("operations");
            }
        }
        final McpEndpoint file = listing(files, task.project(), service);
        final TaskParts parts;
        try {
            parts = RunPlace.recordedParts(context, task.task());
        } catch (final IllegalStateException unreadable) {
            throw unknownToTheTask("this task's record cannot be read");
        }
        if (parts == null) {
            throw unknownToTheTask("this task's record does not say what it was granted");
        }
        return new ToolsGrantedAnswer(
                request.operations().stream()
                        .filter(
                                each ->
                                        allowed(
                                                parts,
                                                file,
                                                service,
                                                kind(each.kind()),
                                                each.name(),
                                                access(each.access())))
                        .toList());
    }

    /** The file as it reads now, not as the socket last took it; its place stays the person's. */
    private static McpEndpoint listing(
            final Files files, final String project, final String service) {
        final McpEndpoint file;
        try {
            file = files.listing(project, service);
        } catch (final CheckImpossible unreadable) {
            throw unknownToTheTask("the project's file cannot be read");
        }
        if (file == null) {
            throw unknownToTheTask("the project's file is not on this machine");
        }
        return file;
    }

    private static CheckImpossible unknownToTheTask(final String detail) {
        return new CheckImpossible(TaskSignatureCheck.Cannot.LISTING_UNREADABLE.word(), detail);
    }

    private static boolean allowed(
            final TaskParts parts,
            final McpEndpoint file,
            final String service,
            final ToolRelease.Kind kind,
            final @Nullable String name,
            final ToolRelease.@Nullable Access access) {
        return parts.grants().getOrDefault(service, ToolRelease.NOTHING).allows(kind, name, access)
                && file.releases()
                        .getOrDefault(service, ToolRelease.NOTHING)
                        .allows(kind, name, access);
    }

    /**
     * The parts of the task that signed. Its name alone says nothing: a later task may have it, or
     * one on another machine, so the key that signed must be the one this machine holds for it.
     */
    private static TaskParts recorded(
            final PoreloContext context, final TaskSignatureCheck.Answer signed)
            throws TaskSignatureCheck.Impossible {
        final TaskIdentities.Result result;
        try {
            result = new TaskIdentities(context).lookup(signed.task(), signed.project());
        } catch (final CommandException unanswered) {
            throw unknown(
                    "the record of "
                            + named(signed)
                            + " cannot be looked up: the container runtime does not answer");
        }
        if (!(result instanceof TaskIdentities.Found found)) {
            throw unknown("the record of " + named(signed) + " is not on this machine");
        }
        final TaskSecrets secrets = new TaskSecrets(context);
        return recorded(
                signed,
                found.identity(),
                identity -> RunPlace.recordedParts(context, identity.container()),
                secrets::signing);
    }

    /**
     * Reads what a task was granted, then its key: the key is given only while the same task still
     * owns its name, so a task that takes the name between the two lends its grant to nobody.
     *
     * @param signed Who signed.
     * @param identity The task of that name found here.
     * @param parts Reads its recorded parts.
     * @param signing Reads its key while it still owns its name.
     * @return The parts.
     * @throws TaskSignatureCheck.Impossible When one of them says nothing, or the key is another.
     */
    static TaskParts recorded(
            final TaskSignatureCheck.Answer signed,
            final TaskIdentity identity,
            final Function<TaskIdentity, @Nullable TaskParts> parts,
            final Function<TaskIdentity, Optional<TaskSecrets.Signing>> signing)
            throws TaskSignatureCheck.Impossible {
        final TaskParts recorded;
        try {
            recorded = parts.apply(identity);
        } catch (final IllegalStateException unreadable) {
            throw unknown("the record of " + named(signed) + " cannot be read");
        }
        final Optional<TaskSecrets.Signing> held = signing.apply(identity);
        if (held.isEmpty()) {
            throw unknown(
                    "the signing key of "
                            + named(signed)
                            + " cannot be read here: the vault is shut, or holds none");
        }
        final String key;
        try {
            key = SshCertificate.read(held.get().certificate()).key();
        } catch (final RuntimeException unreadable) {
            throw unknown("the certificate of " + named(signed) + " kept here cannot be read");
        }
        if (!signed.key().equals(key)) {
            throw unknown(
                    "the record of the task that signed is not on this machine: another "
                            + named(signed)
                            + " is recorded here");
        }
        if (recorded == null) {
            throw unknown("the record of " + named(signed) + " does not say what it was granted");
        }
        return recorded;
    }

    private static String named(final TaskSignatureCheck.Answer signed) {
        return "task " + signed.task() + " of project " + signed.project();
    }

    private static TaskSignatureCheck.Impossible unknown(final String detail) {
        return new TaskSignatureCheck.Impossible(
                TaskSignatureCheck.Cannot.LISTING_UNREADABLE, detail);
    }

    private static ToolRelease.@Nullable Access access(final @Nullable ToolAccess sent) {
        return sent == null
                ? null
                : switch (sent) {
                    case READ -> ToolRelease.Access.READ;
                    case WRITE -> ToolRelease.Access.WRITE;
                };
    }

    private static ToolRelease.@Nullable Kind kind(final RequestKind sent) {
        return switch (sent) {
            case TOOL -> ToolRelease.Kind.TOOL;
            case RESOURCE -> ToolRelease.Kind.RESOURCE;
            case PROMPT -> ToolRelease.Kind.PROMPT;
            case SAMPLING -> ToolRelease.Kind.SAMPLING;
            case NONE -> null;
        };
    }

    private static ToolRelease.Kind kind(final OperationKind sent) {
        return switch (sent) {
            case TOOL -> ToolRelease.Kind.TOOL;
            case RESOURCE -> ToolRelease.Kind.RESOURCE;
            case PROMPT -> ToolRelease.Kind.PROMPT;
            case SAMPLING -> ToolRelease.Kind.SAMPLING;
        };
    }

    private static String word(final ToolRelease.Kind kind) {
        return switch (kind) {
            case TOOL -> OperationKind.TOOL.text();
            case RESOURCE -> OperationKind.RESOURCE.text();
            case PROMPT -> OperationKind.PROMPT.text();
            case SAMPLING -> OperationKind.SAMPLING.text();
        };
    }
}
