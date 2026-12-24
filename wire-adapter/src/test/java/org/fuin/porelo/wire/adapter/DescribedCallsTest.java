package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.Handler;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.junit.jupiter.api.Test;

/** Tests for {@link DescribedCalls}. */
class DescribedCallsTest {

    /** "Find" serves two functions, as a call told apart by its parameters does. */
    private static final Contract FIXTURE =
            new Contract(
                    "fixture",
                    "Fixture",
                    2,
                    1,
                    List.of(
                            new Function("read", true, 0, List.of("Read")),
                            new Function("fork", false, 1, List.of("Fork")),
                            new Function("find-one", false, 0, List.of("Find")),
                            new Function("find-all", false, 0, List.of("Find"))));

    /** The fixture's calls. */
    private enum Operation implements ContractOperation {
        READ("Read", "read"),
        FORK("Fork", "fork"),
        FIND("Find", "find-one");

        private final String call;
        private final String function;

        Operation(final String call, final String function) {
            this.call = call;
            this.function = function;
        }

        @Override
        public String contract() {
            return "Fixture";
        }

        @Override
        public String call() {
            return call;
        }

        @Override
        public String function() {
            return function;
        }

        @Override
        public boolean streams() {
            return false;
        }

        @Override
        public Set<String> members() {
            return Set.of();
        }
    }

    private static Guard<Operation> guard(final String... functions) {
        return DescribedCalls.guard(
                FIXTURE,
                AdapterDescription.of(
                        "acme",
                        List.of(),
                        AdapterDescription.Service.of(FIXTURE, List.of(), functions)),
                function ->
                        new ContractException("NotSupported", 501, Map.of("function", function)));
    }

    private static void run(
            final Guard<Operation> guard, final Operation operation, final Handler handler)
            throws Exception {
        guard.around(operation, new NoCall(), new NoAnswers(), handler);
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndItsHandlerNeverRuns()
            throws Exception {
        // Harm: an adapter that leaves a function out runs its handler all the same.
        final AtomicInteger ran = new AtomicInteger();
        final Handler handler = (call, answers) -> ran.incrementAndGet();

        run(guard("read", "fork"), Operation.FORK, handler);
        assertThat(ran).hasValue(1);

        assertThatThrownBy(() -> run(guard("read"), Operation.FORK, handler))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("NotSupported");
                            assertThat(refused.parameters()).containsEntry("function", "fork");
                        });
        assertThat(ran).as("only where the describe named it").hasValue(1);
    }

    @Test
    void aCallSeveralFunctionsCoverIsLeftToItsHandlerWhichNamesTheOneItNeeds() {
        assertThatThrownBy(
                        () ->
                                run(
                                        guard("read", "find-one"),
                                        Operation.FIND,
                                        (call, answers) -> {
                                            throw new FunctionNotSupported("find-all");
                                        }))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        refused ->
                                assertThat(refused.parameters())
                                        .containsEntry("function", "find-all"));
    }

    @Test
    void aHandlersFailureIsAnsweredFailedWithItsWordsAndAContractsErrorAsItIs() {
        assertThatThrownBy(
                        () ->
                                run(
                                        guard("read"),
                                        Operation.READ,
                                        (call, answers) -> {
                                            throw new IllegalStateException("the forge is away");
                                        }))
                .isInstanceOfSatisfying(
                        Failed.class,
                        failed -> assertThat(failed.message()).isEqualTo("the forge is away"));
        assertThatThrownBy(
                        () ->
                                run(
                                        guard("read"),
                                        Operation.READ,
                                        (call, answers) -> {
                                            throw new IllegalStateException();
                                        }))
                .isInstanceOfSatisfying(
                        Failed.class,
                        failed ->
                                assertThat(failed.message())
                                        .as("never empty")
                                        .isEqualTo("java.lang.IllegalStateException"));
        assertThatThrownBy(
                        () ->
                                run(
                                        guard("read"),
                                        Operation.READ,
                                        (call, answers) -> {
                                            throw new InvalidParameter("name");
                                        }))
                .isInstanceOf(InvalidParameter.class);
    }

    /** A call nobody reads. */
    private static final class NoCall implements Call<WireRecord> {

        @Override
        public org.fuin.porelo.contracts.http.TraceContext trace() {
            return null;
        }

        @Override
        public Caller caller() {
            throw new AssertionError("not asked");
        }

        @Override
        public WireRecord request() {
            throw new AssertionError("not asked");
        }

        @Override
        public Set<String> sent() {
            return Set.of();
        }

        @Override
        public String text(final String name) {
            return "";
        }

        @Override
        public List<String> unknown() {
            return List.of();
        }

        @Override
        public Call<WireRecord> with(final WireRecord request) {
            return this;
        }

        @Override
        public <Q extends WireRecord> Call<Q> as(final Class<Q> request) {
            throw new AssertionError("not asked");
        }

        @Override
        public void afterAnswer(final Runnable next) {}
    }

    /** Answers that go nowhere. */
    private static final class NoAnswers implements Answers<WireRecord> {

        @Override
        public boolean streaming() {
            return false;
        }

        @Override
        public void more(final WireRecord answer) {}

        @Override
        public void last(final WireRecord answer) {}

        @Override
        public boolean open() {
            return true;
        }
    }
}
