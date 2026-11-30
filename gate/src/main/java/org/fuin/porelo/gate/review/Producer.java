package org.fuin.porelo.gate.review;

/** Who gave a comment item, named by its comment channel and never by its content. */
public sealed interface Producer permits OwnerAccount, Task, ForgeAccount {

    /**
     * Returns how the producer is shown.
     *
     * @return For example {@code owner account}, {@code task shop-2} or {@code forge account
     *     octocat}.
     */
    String words();
}
