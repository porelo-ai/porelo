package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.fuin.porelo.contracts.adapter.ecosystem.AddressOrigin;
import org.fuin.porelo.contracts.adapter.ecosystem.DetectAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.FindingPart;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferKind;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedCredentialsAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.SettingsOrigin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Holds each record a plugin works with to the contract's record the mapper turns it into. */
class EcosystemMapperTest {

    static List<Arguments> records() {
        return List.of(
                Arguments.of(Detection.class, DetectAnswer.class),
                Arguments.of(Offers.class, OfferedCredentialsAnswer.class),
                Arguments.of(
                        Finding.class, org.fuin.porelo.contracts.adapter.ecosystem.Finding.class),
                Arguments.of(
                        Unplaced.class, org.fuin.porelo.contracts.adapter.ecosystem.Unplaced.class),
                Arguments.of(Offer.class, org.fuin.porelo.contracts.adapter.ecosystem.Offer.class),
                Arguments.of(
                        NotOffered.class,
                        org.fuin.porelo.contracts.adapter.ecosystem.NotOffered.class),
                Arguments.of(File.class, org.fuin.porelo.contracts.adapter.ecosystem.File.class),
                Arguments.of(
                        Repository.class,
                        org.fuin.porelo.contracts.adapter.ecosystem.Repository.class));
    }

    // Harm: a member the contract gains is dropped on its way, and nobody sees that it is missing.
    @ParameterizedTest
    @MethodSource("records")
    void aRecordHasExactlyTheMembersOfTheContracts(final Class<?> own, final Class<?> contract) {
        assertThat(members(own)).containsExactlyInAnyOrderElementsOf(members(contract));
    }

    static List<Arguments> words() {
        return List.of(
                Arguments.of(Finding.Part.class, FindingPart.class),
                Arguments.of(
                        Finding.Origin.class,
                        org.fuin.porelo.contracts.adapter.ecosystem.Origin.class),
                Arguments.of(Offer.Named.class, AddressOrigin.class),
                Arguments.of(Offer.Kind.class, OfferKind.class),
                Arguments.of(Offer.Origin.class, SettingsOrigin.class));
    }

    // Harm: a word the contract gains fails at the first call that carries it.
    @ParameterizedTest
    @MethodSource("words")
    void anEnumHasExactlyTheWordsOfTheContracts(final Class<?> own, final Class<?> contract) {
        assertThat(names(own)).containsExactlyInAnyOrderElementsOf(names(contract));
    }

    // Harm: a line is cut to an int and names another line of the file.
    @Test
    void aLineBeyondAnIntIsRefused() {
        final var beyond =
                new org.fuin.porelo.contracts.adapter.ecosystem.Unplaced(
                        "f", 4294967297L, "n", false);
        assertThatThrownBy(() -> EcosystemMapper.own(beyond))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line");
    }

    private static List<String> members(final Class<?> type) {
        return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList();
    }

    private static List<String> names(final Class<?> type) {
        return Arrays.stream(type.getEnumConstants()).map(word -> ((Enum<?>) word).name()).toList();
    }
}
