package org.fuin.porelo.gate.review;

/** Who released an outgoing item for its place's write. */
public enum Releaser {
    /** The owner account, by its decision on the held item. */
    OWNER,
    /** The holding rule, for an item that waits for nobody; the owner account never saw it. */
    RULE
}
