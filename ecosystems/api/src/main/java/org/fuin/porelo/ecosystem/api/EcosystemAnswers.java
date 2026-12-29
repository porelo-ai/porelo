package org.fuin.porelo.ecosystem.api;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.adapter.ecosystem.ConfigureAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.ConfigureRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.DetectAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.DetectRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.NotRecognized;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedCredentialsAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedCredentialsRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedSecretAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedSecretRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.ResolveAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.ResolveRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.Unreadable;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.InvalidParameter;

/** Answers the build-tool contract from a plugin. */
final class EcosystemAnswers
        implements org.fuin.porelo.contracts.adapter.ecosystem.EcosystemServer {

    private final Ecosystem ecosystem;

    /**
     * Constructor.
     *
     * @param ecosystem What answers.
     */
    EcosystemAnswers(final Ecosystem ecosystem) {
        this.ecosystem = ecosystem;
    }

    @Override
    public DetectAnswer detect(final Call<DetectRequest> call) {
        final Path directory = path(call.request().directory(), "directory");
        final Path home = path(call.request().home(), "home");
        return EcosystemMapper.answer(answering(() -> ecosystem.detect(directory, home)));
    }

    @Override
    public ResolveAnswer resolve(final Call<ResolveRequest> call) {
        final Path directory = path(call.request().directory(), "directory");
        final Path home = path(call.request().home(), "home");
        final List<Finding> findings =
                given("findings", () -> EcosystemMapper.findings(call.request().findings()));
        final List<Tool> tools =
                given("tools", () -> EcosystemMapper.tools(call.request().tools()));
        return EcosystemMapper.answer(
                answering(() -> ecosystem.resolve(directory, home, findings, tools)));
    }

    @Override
    public OfferedCredentialsAnswer offeredCredentials(final Call<OfferedCredentialsRequest> call) {
        final Path directory = path(call.request().directory(), "directory");
        final Path home = path(call.request().home(), "home");
        return EcosystemMapper.answer(
                answering(() -> ecosystem.offeredCredentials(directory, home)));
    }

    @Override
    public OfferedSecretAnswer offeredSecret(final Call<OfferedSecretRequest> call) {
        final Path directory = path(call.request().directory(), "directory");
        final Path home = path(call.request().home(), "home");
        final String id = required(call.request().id(), "id");
        return new OfferedSecretAnswer(
                answering(() -> ecosystem.offeredSecret(directory, home, id)));
    }

    @Override
    public ConfigureAnswer configure(final Call<ConfigureRequest> call) {
        final List<Repository> repositories =
                given(
                        "repositories",
                        () ->
                                call.request().repositories().stream()
                                        .map(EcosystemMapper::own)
                                        .toList());
        final Extension extension =
                given("extension", () -> Extension.of(call.request().extension()));
        return new ConfigureAnswer(
                answering(() -> ecosystem.configure(repositories, extension)).stream()
                        .map(EcosystemMapper::wire)
                        .toList());
    }

    /** A refusal travels as the contract's error of that name, never as an empty answer. */
    private static <T> T answering(final Supplier<T> call) {
        try {
            return call.get();
        } catch (OfferGone ex) {
            throw new org.fuin.porelo.contracts.adapter.ecosystem.OfferGone(ex.id());
        } catch (EcosystemRefused ex) {
            throw switch (ex.reason()) {
                case NOT_RECOGNIZED -> new NotRecognized();
                case UNREADABLE -> new Unreadable(ex.detail());
            };
        }
    }

    private static Path path(final String value, final String name) {
        // InvalidPathException is an IllegalArgumentException too: a name no path can hold.
        return given(name, () -> Path.of(required(value, name)));
    }

    private static String required(final String value, final String name) {
        if (value.isBlank()) {
            throw new InvalidParameter(name);
        }
        return value;
    }

    /** Refuses, by its name, a parameter that is not what a plugin may be given. */
    private static <T> T given(final String name, final Supplier<T> parameter) {
        try {
            return parameter.get();
        } catch (IllegalArgumentException ex) {
            throw new InvalidParameter(name);
        }
    }
}
