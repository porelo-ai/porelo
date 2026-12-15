package org.fuin.porelo.app.base;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/** Validates a record against what the installed adapter actually serves. */
public final class CredentialAdapters {
    private CredentialAdapters() {}

    /** Returns its checked adapter, refusing unknown services and functions by name. */
    public static AdapterDescription require(PoreloContext context, Credential credential) {
        return require(described(context), credential);
    }

    /** The service a transport's credentials are held under, at the instance of its server. */
    public static final String CHAT = "chat";

    /** The function of {@link #CHAT} a server's registration token serves. */
    public static final String REGISTER = "register";

    /** The function of {@link #CHAT} a person's access token serves to read a conversation. */
    public static final String READ = "read";

    /** The function of {@link #CHAT} a person's access token serves to write in a conversation. */
    public static final String SEND = "send";

    /**
     * Describes every installed adapter once, for a caller that checks several records. An
     * installed transport is an adapter too, of the {@link #CHAT} service: it asks no describe
     * here, since what a record at its server may state is {@link #REGISTER}, {@link #READ} or
     * {@link #SEND} with a token, and what it is lent for is its own describe's word.
     */
    public static List<ForgeAdapters.Described> described(PoreloContext context) {
        final List<ForgeAdapters.Described> all =
                new ArrayList<>(
                        ForgeAdapters.of(context)
                                .described(context.limits().machines(Duration.ofSeconds(10))));
        final Set<String> taken = new HashSet<>();
        all.forEach(row -> taken.add(row.name()));
        for (final String transport :
                TransportDirectory.of(context.paths().messaging()).byName().keySet()) {
            if (taken.add(transport)) {
                all.add(
                        new ForgeAdapters.Described(
                                transport,
                                false,
                                AdapterDescription.of(transport, List.of(), chat()),
                                null));
            } else {
                // An installed adapter of the transport's name serves its chat beside its own.
                for (int i = 0; i < all.size(); i++) {
                    final ForgeAdapters.Described row = all.get(i);
                    final AdapterDescription own = row.description();
                    if (row.name().equals(transport)
                            && own != null
                            && own.service(CHAT).isEmpty()) {
                        final List<AdapterDescription.Service> services =
                                new ArrayList<>(own.services());
                        services.add(chat());
                        all.set(
                                i,
                                new ForgeAdapters.Described(
                                        row.name(),
                                        row.builtIn(),
                                        new AdapterDescription(
                                                own.adapter(), services, own.gitAddresses()),
                                        row.refused()));
                    }
                }
            }
        }
        return all;
    }

    /** The chat service a transport's records are held under. */
    private static AdapterDescription.Service chat() {
        return new AdapterDescription.Service(
                CHAT, "Transport", 1, List.of(READ, REGISTER, SEND), List.of("token"));
    }

    /** Returns its checked adapter against descriptions already asked for. */
    public static AdapterDescription require(
            List<ForgeAdapters.Described> described, Credential credential) {
        final var description =
                described.stream()
                        .filter(row -> row.name().equals(credential.instance().adapter()))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new CredentialRefusal(
                                                "ADAPTER_UNKNOWN",
                                                "unknown adapter "
                                                        + credential.instance().adapter()))
                        .description();
        if (description == null)
            throw new CredentialRefusal(
                    "ADAPTER_UNKNOWN",
                    "adapter " + credential.instance().adapter() + " did not describe itself");
        validate(description, credential);
        return description;
    }

    /**
     * Checks a record's service, functions and kind against what an adapter's describe says.
     *
     * @param description What the adapter serves.
     * @param credential The record.
     * @throws CredentialRefusal Naming what the adapter does not serve.
     */
    public static void validate(AdapterDescription description, Credential credential) {
        if (credential.exception() != null
                && CHAT.equals(credential.exception().service())
                && credential.instance().address().startsWith("http://")
                && java.net.URI.create(credential.instance().address()).getPort() < 0) {
            // Another port of a loopback host is another listener: no record stands for them all.
            throw new CredentialRefusal(
                    "INSTANCE_UNKNOWN",
                    "a chat instance over http names its port, as http://127.0.0.1:8008/");
        }
        if (!description.gitAddresses().isEmpty()
                && org.fuin.porelo.core.project.AddressInstance.of(
                                        List.of(description), credential.instance().address())
                                .adapter()
                        == null) {
            // The describe names the instances it hosts, so a record for another address is not
            // one of this adapter's.
            throw new CredentialRefusal(
                    "INSTANCE_UNKNOWN",
                    "adapter "
                            + description.adapter()
                            + " serves no instance at "
                            + credential.instance().address());
        }
        final var scope = credential.exception();
        if (scope != null
                && "git".equals(scope.service())
                && description.service("git").isEmpty()
                && !description.gitAddresses().isEmpty()) {
            // Every instance whose describe names a git address serves git, as Porelo's own git
            // adapter does.
            final var git =
                    org.fuin.porelo.build.api.ForgeContracts.GIT.service("git").orElseThrow();
            for (final String function : scope.functions()) {
                if (!git.functions().contains(function)) {
                    throw new CredentialRefusal(
                            "FUNCTION_UNKNOWN", "service git has no function " + function);
                }
            }
            if (!git.credentialKinds().contains(credential.kind())) {
                throw new CredentialRefusal(
                        "KIND_REFUSED", "service git takes no " + credential.kind());
            }
        } else if (scope != null) {
            if (description.service(scope.service()).isEmpty())
                throw new CredentialRefusal(
                        "SERVICE_UNKNOWN",
                        "adapter " + description.adapter() + " has no service " + scope.service());
            for (final String function : scope.functions()) {
                if (!description.serves(scope.service(), function))
                    throw new CredentialRefusal(
                            "FUNCTION_UNKNOWN",
                            "service " + scope.service() + " has no function " + function);
                description.requireServes(scope.service(), function);
            }
            takes(description, scope.service(), credential.kind());
        } else {
            boolean takes = false;
            for (final var service : description.services()) {
                if (service.credentialKinds().contains(credential.kind())) {
                    description.requireTakes(service.name(), credential.kind());
                    takes = true;
                }
            }
            if (!takes)
                throw new CredentialRefusal(
                        "KIND_REFUSED",
                        "adapter " + description.adapter() + " takes no " + credential.kind());
        }
    }

    private static void takes(AdapterDescription description, String service, String kind) {
        if (!description.service(service).orElseThrow().credentialKinds().contains(kind))
            throw new CredentialRefusal("KIND_REFUSED", "service " + service + " takes no " + kind);
        description.requireTakes(service, kind);
    }
}
