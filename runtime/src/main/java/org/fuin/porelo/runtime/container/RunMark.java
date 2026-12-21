package org.fuin.porelo.runtime.container;

/**
 * The mark of one run of one task, as the runtime that gave it reads it: opaque to everyone else,
 * who only hands it back to {@link TaskContainers#ask}. A task stopped and started again under the
 * same name is another run with another mark, so an answer about the earlier one never applies to
 * the later.
 *
 * <p>One word with no white space, so it travels to a helper as one argument of its command line.
 *
 * @param value The runtime's own form of it.
 */
public record RunMark(String value) {

    /**
     * Constructor that refuses a form that cannot travel as one word.
     *
     * @param value The runtime's own form of it.
     * @throws IllegalArgumentException If it is empty or holds white space.
     */
    public RunMark {
        if (value.isEmpty() || value.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("a run's mark is one word");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
