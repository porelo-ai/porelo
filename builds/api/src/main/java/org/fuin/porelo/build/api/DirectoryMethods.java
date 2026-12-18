package org.fuin.porelo.build.api;

import static org.fuin.porelo.build.api.Parameters.accessAt;
import static org.fuin.porelo.build.api.Parameters.optional;
import static org.fuin.porelo.build.api.Parameters.required;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ContractMethods;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/** The adapter's side of {@link DirectoryProtocol#INTERFACE}, served beside the build contract. */
final class DirectoryMethods {

    private static final ServiceContract SERVICE = ForgeContracts.DIRECTORY;

    private static final String IFACE = DirectoryProtocol.INTERFACE;

    private DirectoryMethods() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Serves the directory contract on a server that already serves the build contract.
     *
     * @param server The adapter's one server.
     * @param reader What answers.
     * @param description The adapter's describe; a call to a function it does not name is answered
     *     {@code NotSupported} without calling the reader.
     */
    static void register(
            final VarlinkServer server,
            final DirectoryReader reader,
            final AdapterDescription description) {
        final ContractMethods methods = ContractMethods.of(SERVICE);

        methods.handle(
                "Profile",
                (caller, parameters, replies) -> {
                    final OptionalAccess access = Parameters.optionalAccess(parameters);
                    final String login = required(parameters, "login");
                    final PersonProfile profile =
                            answering(access.token(), () -> reader.profile(access, login));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("login", profile.login());
                    if (profile.name() != null) {
                        answer.put("name", profile.name());
                    }
                    if (profile.email() != null) {
                        answer.put("email", profile.email());
                    }
                    replies.last(answer);
                });

        methods.handle(
                "Keys",
                (caller, parameters, replies) -> {
                    final OptionalAccess access = Parameters.optionalAccess(parameters);
                    final String login = required(parameters, "login");
                    final DirectoryReader.KeyKind kind =
                            Parameters.choice(parameters, "kind", DirectoryReader.KeyKind.class);
                    final List<Object> keys = new ArrayList<>();
                    for (final String key :
                            answering(access.token(), () -> reader.keys(access, login, kind))) {
                        keys.add(Dispatch.ed25519(IFACE, key));
                    }
                    replies.last(Map.of("keys", keys));
                });

        methods.handle(
                "Membership",
                (caller, parameters, replies) -> {
                    final ForgeAccess access = accessAt(parameters);
                    final String organization = required(parameters, "organization");
                    final String login = optional(parameters, "login");
                    final DirectoryReader.Role role =
                            answering(
                                    access.token(),
                                    () -> reader.membership(access, organization, login));
                    replies.last(Map.of("role", role.wire()));
                });

        methods.handle(
                "Reach",
                (caller, parameters, replies) -> {
                    final ForgeAccess access = accessAt(parameters);
                    final String organization = required(parameters, "organization");
                    final String repository = required(parameters, "repository");
                    final List<TokenReach> answered =
                            answering(
                                    access.token(),
                                    () -> reader.reach(access, organization, repository));
                    final List<TokenReach.Need> needs =
                            answered.stream().map(TokenReach::need).toList();
                    if (!needs.equals(List.of(TokenReach.Need.values()))) {
                        throw Dispatch.failed(
                                IFACE,
                                "The adapter answered a reach that is not one entry per need, in"
                                        + " the order members, administration, contents,"
                                        + " workflows");
                    }
                    final List<Object> reach = new ArrayList<>();
                    for (final TokenReach each : answered) {
                        reach.add(
                                Map.of(
                                        "need", each.need().wire(),
                                        "permission", each.permission(),
                                        "state", each.state().wire()));
                    }
                    replies.last(Map.of("reach", reach));
                });

        methods.handle(
                "Repositories",
                (caller, parameters, replies) -> {
                    final ForgeAccess access = accessAt(parameters);
                    final String organization = required(parameters, "organization");
                    final String cursor = optional(parameters, "cursor");
                    final RepositoryPage page =
                            answering(
                                    access.token(),
                                    () -> reader.repositories(access, organization, cursor));
                    final List<Object> repositories = new ArrayList<>();
                    for (final Repository each : page.repositories()) {
                        final Map<String, Object> repository = new LinkedHashMap<>();
                        repository.put("name", each.name());
                        if (each.originalUrl() != null) {
                            repository.put("originalUrl", each.originalUrl());
                        }
                        repositories.add(repository);
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("repositories", repositories);
                    if (page.cursor() != null) {
                        answer.put("cursor", page.cursor());
                    }
                    replies.last(answer);
                });

        methods.handle(
                "Installation",
                (caller, parameters, replies) -> {
                    final ForgeAccess access = accessAt(parameters);
                    final boolean sees =
                            answering(access.token(), () -> reader.installation(access));
                    replies.last(Map.of("seesRepositories", Boolean.valueOf(sees)));
                });

        methods.handle(
                "Revision",
                (caller, parameters, replies) -> {
                    final ForgeAccess access = accessAt(parameters);
                    final String repository = required(parameters, "repository");
                    final String commit =
                            answering(access.token(), () -> reader.revision(access, repository));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    if (commit != null) {
                        answer.put("commit", Dispatch.commit(IFACE, commit));
                    }
                    replies.last(answer);
                });

        methods.handle(
                "Reachable",
                (caller, parameters, replies) -> {
                    final ForgeAccess access = accessAt(parameters);
                    final String search = optional(parameters, "search");
                    final String cursor = optional(parameters, "cursor");
                    final ReachablePage page =
                            answering(
                                    access.token(), () -> reader.reachable(access, search, cursor));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put(
                            "repositories",
                            page.repositories().stream().map(DirectoryMethods::reachable).toList());
                    if (page.cursor() != null) {
                        answer.put("cursor", page.cursor());
                    }
                    replies.last(answer);
                });
        methods.register(server, BuildServer.idl(IFACE), description);
    }

    private static Map<String, Object> reachable(final ReachableRepository each) {
        final Map<String, Object> repository = new LinkedHashMap<>();
        repository.put("fullName", each.fullName());
        repository.put("https", each.https());
        if (each.ssh() != null) {
            repository.put("ssh", each.ssh());
        }
        if (each.defaultBranch() != null) {
            repository.put("defaultBranch", each.defaultBranch());
        }
        repository.put("private", Boolean.valueOf(each.isPrivate()));
        if (each.push() != null) {
            repository.put("push", each.push());
        }
        return repository;
    }

    /**
     * A refusal travels as the contract's error of that name, carrying only what it declares; any
     * other failure as {@code Failed}, without the token.
     */
    private static <T> T answering(final @Nullable String token, final Supplier<T> call) {
        try {
            return call.get();
        } catch (FunctionNotSupported ex) {
            throw BuildServer.notSupported(SERVICE, ex.function());
        } catch (ForgeDirectoryRefused ex) {
            final Map<String, Object> said = new LinkedHashMap<>();
            if (ex.reason() == ForgeDirectoryRefused.Reason.RATE_LIMITED) {
                said.put("retryAfter", Long.valueOf(ex.retryAfterSeconds()));
            }
            throw new VarlinkException(DirectoryProtocol.error(ex.reason()), said);
        } catch (VarlinkException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw Dispatch.failed(IFACE, ex, token);
        }
    }
}
