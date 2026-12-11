package org.fuin.porelo.build.api;

import static org.fuin.porelo.build.api.Parameters.accessAt;
import static org.fuin.porelo.build.api.Parameters.flag;
import static org.fuin.porelo.build.api.Parameters.required;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/** The adapter's side of {@link AdminProtocol#INTERFACE}, served beside the build contract. */
final class AdminMethods {

    private static final ServiceContract SERVICE = ForgeContracts.ADMIN;

    private static final String IFACE = AdminProtocol.INTERFACE;

    private AdminMethods() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Serves the administration contract on a server that already serves the build contract.
     *
     * @param server The adapter's one server.
     * @param writer What answers.
     * @param description The adapter's describe; a call to a function it does not name is answered
     *     {@code NotSupported} without calling the writer.
     */
    static void register(
            final VarlinkServer server,
            final AdminWriter writer,
            final AdapterDescription description) {
        server.serving(IFACE, BuildServer.idl(IFACE));

        server.method(
                IFACE,
                "DeployKeys",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "deploy-keys");
                    final ForgeAccess access = accessAt(parameters);
                    final String repository = required(parameters, "repository");
                    final List<DeployKey> answered =
                            answering(
                                    access.token(),
                                    false,
                                    () -> writer.deployKeys(access, repository));
                    final List<Object> keys = new ArrayList<>();
                    for (final DeployKey each : answered) {
                        keys.add(
                                Map.of(
                                        "id", each.id(),
                                        "title", each.title(),
                                        "key", each.key(),
                                        "readOnly", Boolean.valueOf(each.readOnly())));
                    }
                    replies.last(Map.of("keys", keys));
                });

        server.method(
                IFACE,
                "AddDeployKey",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "deploy-keys");
                    final ForgeAccess access = accessAt(parameters);
                    final String repository = required(parameters, "repository");
                    final String title = required(parameters, "title");
                    final String key = required(parameters, "key");
                    final boolean readOnly = flag(parameters, "readOnly");
                    final DeployKeyAdded added =
                            answering(
                                    access.token(),
                                    true,
                                    () ->
                                            writer.addDeployKey(
                                                    access, repository, title, key, readOnly));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("id", added.id());
                    answer.put("added", Boolean.valueOf(added.added()));
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "RemoveDeployKey",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "deploy-keys");
                    final ForgeAccess access = accessAt(parameters);
                    final String repository = required(parameters, "repository");
                    final String id = required(parameters, "id");
                    answering(
                            access.token(),
                            true,
                            () -> {
                                writer.removeDeployKey(access, repository, id);
                                return id;
                            });
                    replies.last(Map.of());
                });

        server.method(
                IFACE,
                "CreateRepository",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "repository-create");
                    final ForgeAccess access = accessAt(parameters);
                    final String organization = required(parameters, "organization");
                    final String name = required(parameters, "name");
                    final boolean isPrivate = flag(parameters, "private");
                    final RepositoryCreated created =
                            answering(
                                    access.token(),
                                    true,
                                    () ->
                                            writer.createRepository(
                                                    access, organization, name, isPrivate));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("url", Dispatch.https(IFACE, created.url()));
                    answer.put("created", Boolean.valueOf(created.created()));
                    replies.last(answer);
                });
    }

    private static void serving(final AdapterDescription description, final String function) {
        BuildServer.serving(description, SERVICE, function);
    }

    /**
     * A refusal travels as the contract's error of that name, carrying only what it declares; any
     * other failure as {@code Failed}, without the token. A read cannot have an unknown outcome:
     * {@code WriteOutcomeUnknown} from one is the adapter's failure.
     */
    private static <T> T answering(
            final String token, final boolean writes, final Supplier<T> call) {
        try {
            return call.get();
        } catch (FunctionNotSupported ex) {
            throw BuildServer.notSupported(SERVICE, ex.function());
        } catch (ForgeAdminRefused ex) {
            if (!writes && ex.reason() == ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN) {
                throw Dispatch.failed(
                        IFACE, "The adapter answered a read with WriteOutcomeUnknown");
            }
            final Map<String, Object> said = new LinkedHashMap<>();
            if (ex.reason() == ForgeAdminRefused.Reason.RATE_LIMITED) {
                said.put("retryAfter", Long.valueOf(ex.retryAfterSeconds()));
            }
            throw new VarlinkException(AdminProtocol.error(ex.reason()), said);
        } catch (VarlinkException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw Dispatch.failed(IFACE, ex, token);
        }
    }
}
