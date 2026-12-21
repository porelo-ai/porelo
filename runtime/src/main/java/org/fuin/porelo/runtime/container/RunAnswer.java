package org.fuin.porelo.runtime.container;

/** What the runtime answers about one run of a task, by its {@link RunMark}. */
public enum RunAnswer {

    /** The run goes on. */
    RUNS,

    /**
     * The run is over: its container stopped, was started again as another run, or does not exist.
     */
    ENDED,

    /**
     * The runtime could not be asked, or did not answer in time: nothing is known, and nothing that
     * needs the run to be over may act on it.
     */
    UNANSWERED
}
