package org.fuin.porelo.wire.varlink;

/**
 * Who makes a call, as the server's source established it before the call was answered.
 *
 * <p>A server hands every method the caller of its call. A caller the source cannot establish is
 * {@link Unknown}, and its connection is closed before any call of it is answered, so a method
 * never sees one.
 */
public sealed interface Caller {

    /**
     * The account that owns the server: a connection of the same user.
     *
     * @param login The account's login, read from the account database by its uid.
     */
    record Owner(String login) implements Caller {}

    /**
     * A task, over the socket Porelo made for it.
     *
     * @param project The task's project.
     * @param task The task's container name.
     */
    record Task(String project, String task) implements Caller {}

    /**
     * A caller the source could not establish.
     *
     * @param why Why, in words, for the server's log.
     */
    record Unknown(String why) implements Caller {}
}
