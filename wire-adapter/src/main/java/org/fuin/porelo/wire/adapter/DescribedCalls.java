package org.fuin.porelo.wire.adapter;

import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.Guard;

/**
 * The guard around every call an adapter's server takes: it holds the calls to what the adapter's
 * describe names, and turns what a handler throws into the contract's errors.
 *
 * <p>A call is answered {@code NotSupported}, without its handler being called, when the describe
 * leaves out the one function covering it, and when the handler refuses a function by {@link
 * FunctionNotSupported}. A call several functions cover is told apart by its parameters, so its
 * handler says which function it needs. Any other failure of a handler that is no error of a
 * contract is answered {@code Failed} with its message.
 */
public final class DescribedCalls {

    private DescribedCalls() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the guard of one contract's calls.
     *
     * @param <O> The contract's calls.
     * @param contract The contract.
     * @param description What the adapter describes.
     * @param notSupported Makes the contract's {@code NotSupported} of a function's name.
     * @return The guard.
     */
    public static <O extends Enum<O> & ContractOperation> Guard<O> guard(
            final Contract contract,
            final AdapterDescription description,
            final Function<String, ContractException> notSupported) {
        return (operation, call, answers, handler) -> {
            final List<org.fuin.porelo.contracts.base.Function> covering =
                    ContractFunctions.covering(contract, operation.call());
            if (covering.size() == 1
                    && !description.serves(contract.service(), covering.getFirst().name())) {
                throw notSupported.apply(covering.getFirst().name());
            }
            try {
                handler.handle(call, answers);
            } catch (FunctionNotSupported ex) {
                throw notSupported.apply(ex.function());
            } catch (ContractException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw failed(ex);
            }
        };
    }

    /**
     * Returns the error a failure is answered with.
     *
     * @param failure The failure.
     * @return {@code Failed} with its message, or its class's name when it has none.
     */
    private static Failed failed(final RuntimeException failure) {
        final String message = failure.getMessage();
        final Failed failed =
                new Failed(
                        message == null || message.isBlank()
                                ? failure.getClass().getName()
                                : message);
        failed.initCause(failure);
        return failed;
    }
}
