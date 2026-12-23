package org.fuin.porelo.build.api;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.fuin.porelo.contracts.adapter.build.BuildAnswer;
import org.fuin.porelo.contracts.adapter.build.Job;
import org.fuin.porelo.contracts.adapter.build.Run;
import org.fuin.porelo.contracts.adapter.review.ForgeAccount;
import org.fuin.porelo.contracts.adapter.review.PullRequestAnswer;
import org.fuin.porelo.contracts.adapter.review.PullRequestState;
import org.fuin.porelo.contracts.adapter.review.SignInAnswer;
import org.fuin.porelo.contracts.adapter.review.SignInKind;

/**
 * Turns the records of the build, review, directory and administration contracts into those an
 * adapter and Porelo work with, and back. Porelo's own check what they are given, so what an
 * adapter answered is held to their bounds here.
 */
final class ForgeMapper {

    private ForgeMapper() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes a build, each log in base64 since it need not be text.
     *
     * @param build The build.
     * @return The answer; without runs when the build names none.
     */
    static BuildAnswer build(final Build build) {
        final List<Job> jobs = new ArrayList<>();
        for (final Build.Job job : build.jobs()) {
            final byte[] log = job.log();
            jobs.add(
                    new Job(
                            job.name(),
                            job.result(),
                            log == null ? null : Base64.getEncoder().encodeToString(log),
                            job.run(),
                            job.failedTests(),
                            job.url()));
        }
        return new BuildAnswer(
                build.verdict(),
                jobs,
                build.detail(),
                build.runs().isEmpty()
                        ? null
                        : build.runs().stream()
                                .map(
                                        run ->
                                                new Run(
                                                        run.name(),
                                                        run.result(),
                                                        run.event(),
                                                        run.id()))
                                .toList());
    }

    /**
     * Reads a build.
     *
     * @param answer The answer.
     * @return The build.
     * @throws IllegalArgumentException When the verdict is none or a log is no base64.
     */
    static Build build(final BuildAnswer answer) {
        final List<Build.Job> jobs = new ArrayList<>();
        for (final Job job : answer.jobs()) {
            final String log = job.log();
            jobs.add(
                    new Build.Job(
                            job.name(),
                            job.result(),
                            log == null ? null : Base64.getDecoder().decode(log),
                            job.run(),
                            job.failedTests(),
                            job.url()));
        }
        final List<Run> runs = answer.runs();
        return new Build(
                answer.verdict(),
                jobs,
                answer.detail(),
                runs == null
                        ? List.of()
                        : runs.stream()
                                .map(
                                        run ->
                                                new Build.Run(
                                                        run.name(),
                                                        run.result(),
                                                        run.event(),
                                                        run.id()))
                                .toList());
    }

    /**
     * Writes a pull request's facts.
     *
     * @param facts The facts.
     * @return The answer.
     */
    static PullRequestAnswer facts(final ReviewFacts facts) {
        final ReviewFacts.Account account = facts.account();
        final PullRequestOpening opening = facts.opening();
        return new PullRequestAnswer(
                facts.repository(),
                facts.head(),
                facts.base(),
                facts.mergeBase(),
                state(facts.state()),
                facts.approved(),
                facts.mergeCommit(),
                facts.mergedHead(),
                facts.decidedAt() == null ? null : facts.decidedAt().toString(),
                account == null ? null : new ForgeAccount(account.id(), account.login()),
                opening.author(),
                opening.authorId(),
                opening.branch(),
                opening.sourceOwner(),
                opening.baseBranch(),
                opening.openedAt() == null ? null : opening.openedAt().toString(),
                facts.number());
    }

    /**
     * Reads a pull request's facts.
     *
     * @param answer The answer.
     * @return The facts.
     * @throws IllegalArgumentException When a member is not what {@link ReviewFacts} takes.
     */
    static ReviewFacts facts(final PullRequestAnswer answer) {
        final ForgeAccount account = answer.account();
        return new ReviewFacts(
                answer.repository(),
                answer.head(),
                answer.base(),
                answer.mergeBase(),
                state(answer.state()),
                answer.approved(),
                answer.mergeCommit(),
                answer.mergedHead(),
                PullRequestOpening.time(answer.decidedAt(), "decidedAt"),
                account == null ? null : new ReviewFacts.Account(account.id(), account.login()),
                new PullRequestOpening(
                        answer.author(),
                        answer.authorId(),
                        answer.branch(),
                        answer.sourceOwner(),
                        answer.baseBranch(),
                        PullRequestOpening.time(answer.openedAt(), "openedAt")),
                answer.number());
    }

    /**
     * Writes a listed pull request.
     *
     * @param row The row.
     * @return The contract's.
     */
    static org.fuin.porelo.contracts.adapter.review.PullRequestRow row(final PullRequestRow row) {
        final PullRequestOpening opening = row.opening();
        return new org.fuin.porelo.contracts.adapter.review.PullRequestRow(
                row.url(),
                row.number(),
                row.title(),
                row.head(),
                state(row.state()),
                opening.author(),
                opening.authorId(),
                opening.branch(),
                opening.sourceOwner(),
                opening.baseBranch(),
                opening.openedAt() == null ? null : opening.openedAt().toString());
    }

    /**
     * Reads a listed pull request.
     *
     * @param row The contract's.
     * @return The row.
     * @throws IllegalArgumentException When a member is not what {@link PullRequestRow} takes.
     */
    static PullRequestRow row(final org.fuin.porelo.contracts.adapter.review.PullRequestRow row) {
        return new PullRequestRow(
                row.url(),
                row.number(),
                row.title(),
                row.head(),
                state(row.state()),
                new PullRequestOpening(
                        row.author(),
                        row.authorId(),
                        row.branch(),
                        row.sourceOwner(),
                        row.baseBranch(),
                        PullRequestOpening.time(row.openedAt(), "openedAt")));
    }

    /**
     * Writes a pull request's state.
     *
     * @param state The state.
     * @return The contract's.
     */
    static PullRequestState state(final ReviewFacts.State state) {
        return PullRequestState.valueOf(state.name());
    }

    /**
     * Reads a pull request's state.
     *
     * @param state The contract's.
     * @return The state.
     */
    static ReviewFacts.State state(final PullRequestState state) {
        return ReviewFacts.State.valueOf(state.name());
    }

    /**
     * Writes how an instance grants a token.
     *
     * @param grant The grant.
     * @return The answer.
     */
    static SignInAnswer grant(final SignInGrant grant) {
        return new SignInAnswer(
                SignInKind.valueOf(grant.kind().name()),
                grant.authorizationUrl(),
                grant.tokenUrl(),
                grant.clientId(),
                grant.scopes());
    }

    /**
     * Reads how an instance grants a token.
     *
     * @param answer The answer.
     * @return The grant.
     * @throws IllegalArgumentException When a member is not what {@link SignInGrant} takes.
     */
    static SignInGrant grant(final SignInAnswer answer) {
        return new SignInGrant(
                SignInGrant.Kind.valueOf(answer.kind().name()),
                answer.authorizationUrl(),
                answer.tokenUrl(),
                answer.clientId(),
                answer.scopes());
    }

    /**
     * Writes how far a token reaches for one need.
     *
     * @param reach The reach.
     * @return The contract's.
     */
    static org.fuin.porelo.contracts.adapter.directory.TokenReach reach(final TokenReach reach) {
        return new org.fuin.porelo.contracts.adapter.directory.TokenReach(
                org.fuin.porelo.contracts.adapter.directory.ReachNeed.valueOf(reach.need().name()),
                reach.permission(),
                org.fuin.porelo.contracts.adapter.directory.ReachState.valueOf(
                        reach.state().name()));
    }

    /**
     * Reads how far a token reaches for one need.
     *
     * @param reach The contract's.
     * @return The reach.
     * @throws IllegalArgumentException When the permission is blank.
     */
    static TokenReach reach(final org.fuin.porelo.contracts.adapter.directory.TokenReach reach) {
        return new TokenReach(
                TokenReach.Need.valueOf(reach.need().name()),
                reach.permission(),
                TokenReach.State.valueOf(reach.state().name()));
    }

    /**
     * Writes an organization's repository.
     *
     * @param repository The repository.
     * @return The contract's.
     */
    static org.fuin.porelo.contracts.adapter.directory.Repository repository(
            final Repository repository) {
        return new org.fuin.porelo.contracts.adapter.directory.Repository(
                repository.name(), repository.originalUrl());
    }

    /**
     * Reads an organization's repository.
     *
     * @param repository The contract's.
     * @return The repository.
     * @throws IllegalArgumentException When its name is blank.
     */
    static Repository repository(
            final org.fuin.porelo.contracts.adapter.directory.Repository repository) {
        return new Repository(repository.name(), repository.originalUrl());
    }

    /**
     * Writes a repository a token's account reaches.
     *
     * @param repository The repository.
     * @return The contract's.
     */
    static org.fuin.porelo.contracts.adapter.directory.ReachableRepository reachable(
            final ReachableRepository repository) {
        return new org.fuin.porelo.contracts.adapter.directory.ReachableRepository(
                repository.fullName(),
                repository.https(),
                repository.ssh(),
                repository.defaultBranch(),
                repository.isPrivate(),
                repository.push());
    }

    /**
     * Reads a repository a token's account reaches.
     *
     * @param repository The contract's.
     * @return The repository.
     * @throws IllegalArgumentException When its name or address is blank.
     */
    static ReachableRepository reachable(
            final org.fuin.porelo.contracts.adapter.directory.ReachableRepository repository) {
        return new ReachableRepository(
                repository.fullName(),
                repository.https(),
                repository.ssh(),
                repository.defaultBranch(),
                repository.private_(),
                repository.push());
    }

    /**
     * Writes a deploy key.
     *
     * @param key The key.
     * @return The contract's.
     */
    static org.fuin.porelo.contracts.adapter.admin.DeployKey deployKey(final DeployKey key) {
        return new org.fuin.porelo.contracts.adapter.admin.DeployKey(
                key.id(), key.title(), key.key(), key.readOnly());
    }

    /**
     * Reads a deploy key.
     *
     * @param key The contract's.
     * @return The key.
     * @throws IllegalArgumentException When its id or the key itself is blank.
     */
    static DeployKey deployKey(final org.fuin.porelo.contracts.adapter.admin.DeployKey key) {
        return new DeployKey(key.id(), key.title(), key.key(), key.readOnly());
    }
}
