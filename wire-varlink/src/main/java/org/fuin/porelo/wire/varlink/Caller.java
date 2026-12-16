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
     * @param login The JDK's name for the socket directory's owner: the account's login, or the
     *     uid's number when the system holds no login for it. It names the account the process runs
     *     as, never a person, and is never an identity for an audit.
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
