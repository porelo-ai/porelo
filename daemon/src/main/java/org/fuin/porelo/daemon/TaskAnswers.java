package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.task.SourceChecks;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.HandedFile;
import org.fuin.porelo.contracts.daemon.common.HostKey;
import org.fuin.porelo.contracts.daemon.common.MadeCheckout;
import org.fuin.porelo.contracts.daemon.common.StartsHold;
import org.fuin.porelo.contracts.daemon.taskcontrol.SourceCheck;

/** Writes the area's own types as the records that more than one of a task's contracts answers. */
final class TaskAnswers {

    private TaskAnswers() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes a file handed to a task.
     *
     * @param file The file.
     * @return It.
     */
    static HandedFile handedFile(final HandIns.HandedFile file) {
        return HandedFile.builder()
                .name(file.name())
                .bytes(file.bytes())
                .sha256(file.sha256())
                .at(file.at())
                .by(file.by())
                .run(file.run())
                .from(file.from())
                .build();
    }

    /**
     * Writes a hold on starts.
     *
     * @param hold The hold.
     * @return It; {@code by} and {@code reasons} only where it has them.
     */
    static StartsHold startsHold(final StartsHolds.Hold hold) {
        final StartsHold.Builder answer =
                StartsHold.builder().kind(hold.kind()).id(hold.id()).since(hold.since());
        final String by = hold.by();
        if (by != null) {
            answer.by(by);
        }
        final List<String> reasons = hold.reasons();
        if (reasons != null) {
            answer.reasons(reasons);
        }
        return answer.build();
    }

    /**
     * Writes a step of a start.
     *
     * @param step The step.
     * @return It; its container and directory only once it names them.
     */
    static org.fuin.porelo.contracts.daemon.taskcontrol.StartStep startStep(final StartStep step) {
        final var answer =
                org.fuin.porelo.contracts.daemon.taskcontrol.StartStep.builder()
                        .step(step.step().name())
                        .state(step.state().name())
                        .text(step.text())
                        .waitingOn(step.waitingOn())
                        .cause(step.cause());
        if (!step.container().isEmpty()) {
            answer.container(step.container());
        }
        if (!step.directory().isEmpty()) {
            answer.directory(step.directory());
        }
        return answer.build();
    }

    /**
     * Writes a checkout Porelo made.
     *
     * @param made The checkout.
     * @return It.
     */
    static MadeCheckout madeCheckout(final MadeCheckouts.Made made) {
        return written(MadeCheckout.read(made.asMap()));
    }

    /**
     * Asks a host for the keys it offers and, when this machine never met it, its forge which of
     * them it publishes. Both reach the network.
     *
     * @param context The machine.
     * @param asking The questions to forges this answer asks, which share one time limit.
     * @param host The host on its port.
     * @return The keys, each without the line it would be recorded as.
     */
    static List<HostKey> hostKeys(
            final PoreloContext context, final PublishedHostKeys.Asking asking, final String host) {
        final boolean met = HostKeys.known(context.paths().xdg(), host);
        return HostKeys.offeredBy(context.runner(), host).stream()
                .map(
                        key ->
                                HostKey.builder()
                                        .type(key.type())
                                        .fingerprint(key.fingerprint())
                                        .published(
                                                met
                                                        ? null
                                                        : asking.published(host, key.fingerprint()))
                                        .build())
                .toList();
    }

    /**
     * Writes the checks of a checkout's sources, a host this machine never met with the keys it
     * offers now.
     *
     * @param context The machine.
     * @param asking The questions to forges this answer asks.
     * @param checks The checks.
     * @return One for each; what is not known is left out.
     */
    static List<SourceCheck> sourceChecks(
            final PoreloContext context,
            final PublishedHostKeys.Asking asking,
            final List<SourceChecks.Check> checks) {
        return checks.stream().map(check -> sourceCheck(context, asking, check)).toList();
    }

    private static SourceCheck sourceCheck(
            final PoreloContext context,
            final PublishedHostKeys.Asking asking,
            final SourceChecks.Check check) {
        final SourceCheck.Builder answer =
                SourceCheck.builder()
                        .directory(check.directory())
                        .outcome(check.outcome().name())
                        .detail(check.detail())
                        .address(check.address())
                        .branch(check.branch())
                        .pushChecked(check.pushChecked());
        final MissingCredential missing = check.missing();
        if (missing != null) {
            answer.missing(missingCredential(missing));
        }
        final String host = check.host();
        if (host != null) {
            answer.host(host).hostKeys(hostKeys(context, asking, host));
        }
        return answer.build();
    }

    /**
     * Writes a credential a person has to store.
     *
     * @param missing The credential.
     * @return It.
     */
    static org.fuin.porelo.contracts.daemon.common.MissingCredential missingCredential(
            final MissingCredential missing) {
        return written(
                org.fuin.porelo.contracts.daemon.common.MissingCredential.read(missing.asMap()));
    }

    /**
     * Takes an answer from a document another surface prints or a file keeps, so both say the same
     * from one writing of it.
     *
     * @param <A> The answer.
     * @param reading The document, read as the contract's record.
     * @return The answer.
     * @throws Failed Naming the first place that is not what the contract says, never its value.
     */
    static <A> A written(final Reading<A> reading) {
        final A answer = reading.value();
        if (answer == null) {
            throw new Failed(
                    "what is recorded cannot be answered: "
                            + reading.faults().getFirst().place()
                            + " is not what the contract says");
        }
        return answer;
    }
}
