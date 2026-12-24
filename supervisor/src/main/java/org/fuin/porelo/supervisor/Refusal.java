package org.fuin.porelo.supervisor;

import java.io.IOException;

/** Why a connection is not carried, in fixed words that repeat nothing the task sent. */
final class Refusal extends IOException {

    private static final long serialVersionUID = 1L;

    Refusal(String why) {
        super(why);
    }
}
