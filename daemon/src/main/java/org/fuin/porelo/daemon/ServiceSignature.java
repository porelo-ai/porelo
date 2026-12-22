package org.fuin.porelo.daemon;

import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.ServiceSigner;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.daemon.taskcertificates.CertificateEnded;
import org.fuin.porelo.contracts.daemon.taskcertificates.Operation;
import org.fuin.porelo.contracts.daemon.taskcertificates.ServiceNotSigned;
import org.fuin.porelo.contracts.daemon.taskcertificates.SignForAnswer;
import org.fuin.porelo.contracts.daemon.taskcertificates.SignForRequest;
import org.fuin.porelo.contracts.daemon.taskcertificates.TaskUncertified;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.MethodNotFound;
import org.fuin.porelo.core.project.McpEndpoint;

/**
 * Signs a request to a service as a task: the task is its socket's, never a parameter, and its key
 * and certificate are read from the vault at this call and dropped after it.
 */
final class ServiceSignature {

    private ServiceSignature() {}

    /**
     * Signs.
     *
     * @param context The machine.
     * @param call The call, on a task's socket and while its file's section is bound.
     * @return The armored signature and the principal it names.
     */
    static SignForAnswer sign(final PoreloContext context, final Call<SignForRequest> call) {
        if (!(call.caller() instanceof Caller.Task task) || !TaskGuard.ALLOWED.isBound()) {
            throw MethodNotFound.of(Operation.SIGN_FOR);
        }
        final SignForRequest request = call.request();
        final String service = request.service();
        if (!McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new InvalidParameter("service");
        }
        if (!TaskGuard.ALLOWED.get().signsFor(service)) {
            throw new ServiceNotSigned(service);
        }
        final byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(request.bytes());
        } catch (IllegalArgumentException notBase64) {
            throw new InvalidParameter("bytes");
        }
        final String project = task.project();
        if (!(new TaskIdentities(context).lookup(task.task(), project)
                instanceof TaskIdentities.Found found)) {
            throw new TaskUncertified("the identity of " + task.task() + " cannot be read");
        }
        final TaskIdentity identity = found.identity();
        final TaskSecrets secrets = new TaskSecrets(context);
        try {
            final ServiceSigner.Signed signed =
                    ServiceSigner.sign(
                            service,
                            project,
                            identity.task(),
                            bytes,
                            () -> secrets.signing(identity),
                            Instant.now());
            return new SignForAnswer(signed.signature(), signed.principal());
        } catch (ServiceSigner.Refused refused) {
            throw switch (refused.why()) {
                case NOT_A_REQUEST -> new InvalidParameter("bytes");
                case UNCERTIFIED ->
                        new TaskUncertified(Objects.requireNonNull(refused.getMessage()));
                case ENDED ->
                        new CertificateEnded(
                                ServiceSigner.principal(project, identity.task()),
                                refused.ended().map(String::valueOf).orElse(""));
            };
        }
    }
}
