package org.fuin.porelo.app.task;

import org.fuin.porelo.contracts.http.ContractException;

/** The words a person is given for a call of the daemon that failed. */
public final class ErrorSaid {

    private ErrorSaid() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a failure's words: an error the contract names is said with its parameters, which its
     * own message leaves out, and the reason is in them.
     *
     * @param failure What the call threw.
     * @return Such as {@code NoSuchTask {task=porelo-uc-t}}.
     */
    public static String of(final Exception failure) {
        return failure instanceof ContractException said
                ? said.error() + " " + said.parameters()
                : String.valueOf(failure.getMessage());
    }
}
