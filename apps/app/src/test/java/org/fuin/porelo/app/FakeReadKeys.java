package org.fuin.porelo.app;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.organization.ForgeReadKeys;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.jspecify.annotations.Nullable;

/**
 * The read keys of one repository as a forge adapter answers for them, kept in memory: what a
 * caller does with the answer is what the caller's tests check, the forge's own words are the
 * adapter's.
 */
final class FakeReadKeys implements ForgeReadKeys {

    /** The keys the repository holds, as the public half and the title each was added under. */
    final List<String[]> held = new ArrayList<>();

    final List<String> added = new ArrayList<>();
    final List<String> removed = new ArrayList<>();
    final List<String> tokens = new ArrayList<>();

    /** What every call refuses with, or {@code null} to answer. */
    @Nullable Refused refuse;

    @Nullable String revision;

    /** Records the token a call was made with, as the one lent to the adapter. */
    FakeReadKeys askedWith(final String token) {
        tokens.add(token);
        return this;
    }

    private void refuseIfAsked() {
        if (refuse != null) {
            throw refuse;
        }
    }

    @Override
    public boolean add(final String key, final String title) {
        refuseIfAsked();
        for (final String[] each : held) {
            if (each[0].equals(key)) {
                return false;
            }
        }
        held.add(new String[] {key, title});
        added.add(key + "|" + title);
        return true;
    }

    @Override
    public boolean remove(final String key) {
        refuseIfAsked();
        final boolean found = held.removeIf(each -> each[0].equals(key));
        if (found) {
            removed.add(key);
        }
        return found;
    }

    @Override
    public boolean removeHosts(final String key, final String title) {
        throw new AssertionError("only a give-up removes by title");
    }

    @Override
    public @Nullable String revision() {
        return revision;
    }
}
