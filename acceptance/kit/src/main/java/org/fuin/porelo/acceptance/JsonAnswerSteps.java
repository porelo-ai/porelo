package org.fuin.porelo.acceptance;

import io.cucumber.java.en.Then;

/**
 * Reads the last command's {@code --json} answer by path, so that no suite keeps a reader of its
 * own and no scenario cuts a fact out of printed text.
 *
 * <p>The path syntax is {@link JsonAnswer}'s: dot-separated keys, {@code [n]} for an array's entry
 * and {@code ["key"]} for a key holding a dot or a bracket. A boolean, a number or null compares by
 * its JSON text, a string by its value.
 */
public class JsonAnswerSteps {

    private final World world;

    /**
     * Constructor with the scenario's state.
     *
     * @param world What the scenario holds.
     */
    public JsonAnswerSteps(World world) {
        this.world = world;
    }

    /**
     * Asserts that the last command's JSON answer holds a value at a path.
     *
     * @param path Where, such as {@code agents[0].defaultProvider}.
     * @param value What it must read as.
     */
    @Then("its JSON answer has {string} equal to {string}")
    public void hasEqualTo(String path, String value) {
        final JsonAnswer answer = answer();
        final String found = answer.text(path);
        if (!found.equals(value)) {
            throw answer.failure(
                    path, "is \"" + answer.redacted(found) + "\", not \"" + value + "\"");
        }
    }

    /**
     * Asserts that no entry of an array in the last command's JSON answer has a key of a value.
     *
     * <p>Every entry must have the key: an answer whose entries lost it would pass this step
     * whatever they held.
     *
     * @param path The array, such as {@code tasks}.
     * @param key The key each entry is read by.
     * @param value The value none may read as.
     */
    @Then("its JSON answer has no entry in {string} whose {string} is {string}")
    public void hasNoEntry(String path, String key, String value) {
        final JsonAnswer answer = answer();
        final java.util.Optional<JsonAnswer> found = answer.entry(path, key, value);
        if (found.isPresent()) {
            throw answer.failure(path, "has an entry whose " + key + " is \"" + value + "\"");
        }
    }

    private JsonAnswer answer() {
        return JsonAnswer.parse("the last command", world.output().out(), world::redact);
    }
}
