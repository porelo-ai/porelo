package org.fuin.porelo.app.task;

/**
 * Where a start's notices and its end go, as they happen: a command line prints them, the daemon
 * sends them on or keeps them.
 */
public interface StartNotices {

    /**
     * Takes one notice, in the order the start says them.
     *
     * @param notice The notice.
     */
    void notice(Notice notice);

    /**
     * Takes how the start ended, once, when it is known and before the start's last tidying up says
     * anything more.
     *
     * @param result How it ended.
     */
    void ended(StartResult result);

    /** Asks that what was taken so far is shown now; nothing by default. */
    default void flush() {}
}
