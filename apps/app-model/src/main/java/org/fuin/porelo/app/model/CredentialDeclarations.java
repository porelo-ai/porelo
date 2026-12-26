package org.fuin.porelo.app.model;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.app.account.CredentialConfirmation;
import org.fuin.porelo.app.account.CredentialRecords;
import org.fuin.porelo.app.account.CredentialStoring;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * Checks and records a credential as {@link CredentialStoring}, with what serves a record beside
 * the installed adapters: a provider's own file and an installed transport.
 */
public final class CredentialDeclarations extends CredentialStoring {
    private final PoreloContext context;
    private @Nullable List<ForgeAdapters.Described> given;

    /** Uses the installed adapter or SSH identity question. */
    public CredentialDeclarations(PoreloContext context) {
        super(context);
        this.context = context;
    }

    /** Uses an injected account question for a local test. */
    public CredentialDeclarations(
            PoreloContext context, CredentialConfirmation.AccountProbe accounts) {
        super(context, accounts);
        this.context = context;
    }

    /**
     * Takes the adapters' descriptions as given, instead of asking each installed adapter, for a
     * test that has none installed.
     *
     * @param rows What the adapters describe.
     * @return This.
     */
    CredentialDeclarations describedBy(final List<ForgeAdapters.Described> rows) {
        this.given = rows;
        return this;
    }

    /** Runs at each {@link CredentialRecords.Step}; nothing outside a test. */
    private Consumer<CredentialRecords.Step> steps = step -> {};

    /**
     * Runs something at each step of a write of a secret and its record, for a test that fails the
     * vault or the registry at a step.
     *
     * @param hook What runs at a step.
     * @return This.
     */
    CredentialDeclarations steppingThrough(final Consumer<CredentialRecords.Step> hook) {
        this.steps = hook;
        return this;
    }

    @Override
    protected void step(final CredentialRecords.Step step) {
        steps.accept(step);
    }

    /**
     * Checks a record against what serves it: an installed adapter's describe, or, for a model
     * call, the provider's own file, which plays the adapter and takes its three kinds.
     */
    @Override
    protected void checkAdapter(final Credential record) {
        final String refusal = context.declaredProviders().refusal(record.instance().adapter());
        if (refusal != null) {
            throw new CredentialRefusal("ADAPTER_UNKNOWN", refusal);
        }
        if (ProviderCredentials.isModel(context, record)) {
            ProviderCredentials.requireKind(record);
        } else {
            super.checkAdapter(record);
        }
    }

    @Override
    protected List<ForgeAdapters.Described> describe() {
        final List<ForgeAdapters.Described> rows = given;
        return rows != null ? rows : describedAdapters(context);
    }

    /**
     * Describes every installed adapter once, for a caller that checks several records. An
     * installed transport is an adapter too, of the {@link CredentialAdapters#CHAT} service: it
     * asks no describe here, since what a record at its server may state is {@link
     * CredentialAdapters#REGISTER}, {@link CredentialAdapters#READ} or {@link
     * CredentialAdapters#SEND} with a token, and what it is lent for is its own describe's word.
     */
    public static List<ForgeAdapters.Described> describedAdapters(final PoreloContext context) {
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
                            && own.service(CredentialAdapters.CHAT).isEmpty()) {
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
                CredentialAdapters.CHAT,
                "Transport",
                1,
                List.of(
                        CredentialAdapters.READ,
                        CredentialAdapters.REGISTER,
                        CredentialAdapters.SEND),
                List.of("token"));
    }

    /**
     * Writes a record as it is, with no value, account or collision check, for a test that needs a
     * credentials file to read.
     */
    void recordOnly(Credential record) throws IOException {
        records()
                .underRegistryLockDoing(
                        () -> {
                            final List<Credential> next =
                                    new ArrayList<>(
                                            CredentialRegistry.read(
                                                            context.paths()
                                                                    .vault()
                                                                    .credentialRegistry())
                                                    .all()
                                                    .stream()
                                                    .filter(old -> !old.id().equals(record.id()))
                                                    .toList());
                            next.add(record);
                            records().write(next);
                        });
    }

    /** Quotes one scalar as accepted by YAML. */
    static String quoted(String value) {
        return Json.write(value);
    }
}
