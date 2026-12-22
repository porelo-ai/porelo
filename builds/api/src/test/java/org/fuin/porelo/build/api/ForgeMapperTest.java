package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.adapter.build.BuildAnswer;
import org.fuin.porelo.contracts.adapter.build.Job;
import org.fuin.porelo.contracts.adapter.build.Run;
import org.fuin.porelo.contracts.adapter.directory.ReachNeed;
import org.fuin.porelo.contracts.adapter.directory.ReachState;
import org.fuin.porelo.contracts.adapter.review.ForgeAccount;
import org.fuin.porelo.contracts.adapter.review.PullRequestAnswer;
import org.fuin.porelo.contracts.adapter.review.PullRequestState;
import org.fuin.porelo.contracts.adapter.review.SignInAnswer;
import org.fuin.porelo.contracts.adapter.review.SignInKind;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Holds each record an adapter works with to the contract's record the mapper turns it into. */
class ForgeMapperTest {

    static List<Arguments> records() {
        return List.of(
                Arguments.of(Build.class, BuildAnswer.class),
                Arguments.of(Build.Job.class, Job.class),
                Arguments.of(Build.Run.class, Run.class),
                Arguments.of(ReviewFacts.class, PullRequestAnswer.class),
                Arguments.of(ReviewFacts.Account.class, ForgeAccount.class),
                Arguments.of(
                        PullRequestRow.class,
                        org.fuin.porelo.contracts.adapter.review.PullRequestRow.class),
                Arguments.of(SignInGrant.class, SignInAnswer.class),
                Arguments.of(
                        TokenReach.class,
                        org.fuin.porelo.contracts.adapter.directory.TokenReach.class),
                Arguments.of(
                        Repository.class,
                        org.fuin.porelo.contracts.adapter.directory.Repository.class),
                Arguments.of(
                        ReachableRepository.class,
                        org.fuin.porelo.contracts.adapter.directory.ReachableRepository.class),
                Arguments.of(
                        DeployKey.class, org.fuin.porelo.contracts.adapter.admin.DeployKey.class));
    }

    // Harm: a member the contract gains is dropped on its way, and nobody sees that it is missing.
    @ParameterizedTest
    @MethodSource("records")
    void aRecordHasExactlyTheMembersOfTheContracts(final Class<?> own, final Class<?> contract) {
        assertThat(members(own)).containsExactlyInAnyOrderElementsOf(members(contract));
    }

    static List<Arguments> words() {
        return List.of(
                Arguments.of(ReviewFacts.State.class, PullRequestState.class),
                Arguments.of(SignInGrant.Kind.class, SignInKind.class),
                Arguments.of(TokenReach.Need.class, ReachNeed.class),
                Arguments.of(TokenReach.State.class, ReachState.class));
    }

    // Harm: a word the contract gains fails at the first call that carries it.
    @ParameterizedTest
    @MethodSource("words")
    void anEnumHasExactlyTheWordsOfTheContracts(final Class<?> own, final Class<?> contract) {
        assertThat(names(own)).containsExactlyInAnyOrderElementsOf(names(contract));
    }

    /** The members on the wire: an opening's stand beside the others, and private is no name. */
    private static List<String> members(final Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
                .flatMap(
                        member ->
                                member.getType() == PullRequestOpening.class
                                        ? Arrays.stream(
                                                PullRequestOpening.class.getRecordComponents())
                                        : Stream.of(member))
                .map(RecordComponent::getName)
                .map(name -> name.equals("isPrivate") || name.equals("private_") ? "private" : name)
                .toList();
    }

    private static List<String> names(final Class<?> type) {
        return Arrays.stream(type.getEnumConstants()).map(word -> ((Enum<?>) word).name()).toList();
    }
}
