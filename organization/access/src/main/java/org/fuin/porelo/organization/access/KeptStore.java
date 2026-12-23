package org.fuin.porelo.organization.access;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.jspecify.annotations.Nullable;

/**
 * An organization opened from the repository its settings name. With a state directory it keeps a
 * trust record, so that a later read goes on from what an earlier one accepted, and refuses a state
 * that does not continue it.
 */
public interface KeptStore {

    /** Whether a display refresh still belongs to the configured organization. */
    @FunctionalInterface
    interface Current {
        /**
         * Checks that the requesting display's organization is still configured.
         *
         * @return Whether it is still current.
         * @throws IOException When the settings cannot be checked.
         */
        boolean check() throws IOException;
    }

    /** What makes this organization the one the settings name, given what was read of it. */
    @FunctionalInterface
    interface Settling {
        /**
         * Writes the settings.
         *
         * @param answers What was read of the organization.
         * @throws IOException When they cannot be written; the organization they name stays.
         */
        void settle(OrganizationQuestions answers) throws IOException;
    }

    /**
     * A locally validated kept value; neither field grants authority for a decision.
     *
     * @param answers What the record kept.
     * @param checkedAt Its complete check time, or null when unknown.
     */
    record Checked(OrganizationQuestions answers, @Nullable Instant checkedAt) {}

    /**
     * Fetches the organization and answers from what its history proves.
     *
     * @param identities Who says whose keys are whose.
     * @return The answers.
     * @throws org.fuin.porelo.organization.OrganizationUnreachable When it cannot be reached.
     * @throws IOException When it cannot be read, or the record cannot be kept.
     */
    OrganizationQuestions read(IdentitySource identities) throws IOException;

    /**
     * Reads the organization as {@link #read(IdentitySource)} does, for a person who puts it in the
     * place of another. The other's record is set aside without a warning, and only once the
     * settings are written: whatever fails before leaves it as it is.
     *
     * @param identities Who says whose keys are whose.
     * @param replaced The other's repository address, as the settings name it.
     * @param settling Writes the settings.
     * @return The answers.
     * @throws org.fuin.porelo.organization.OrganizationUnreachable When it cannot be reached.
     * @throws IOException When it cannot be read, or the settings or the record cannot be written.
     */
    OrganizationQuestions replace(IdentitySource identities, String replaced, Settling settling)
            throws IOException;

    /**
     * Refreshes display state only while its configuration is current. Decisions always use {@link
     * #read(IdentitySource)}.
     *
     * @param identities Who says whose keys are whose.
     * @param current Whether the requesting display still belongs to this organization.
     * @return A fresh answer, or empty for an obsolete request.
     * @throws IOException When the source or the settings cannot be read.
     */
    Optional<OrganizationQuestions> refresh(IdentitySource identities, Current current)
            throws IOException;

    /**
     * Answers at a revision an earlier answer named, which the kept record must lead to.
     *
     * @param identities Who says whose keys are whose.
     * @param revision The revision.
     * @return The answers, at that revision.
     * @throws IOException When it cannot be fetched or read.
     */
    OrganizationQuestions read(IdentitySource identities, String revision) throws IOException;

    /**
     * Answers from a checkout of the organization on this machine, fetching nothing.
     *
     * @param checkout The checkout's top directory.
     * @param identities Who says whose keys are whose.
     * @return The answers.
     * @throws IOException When it cannot be read, or the record cannot be kept.
     */
    OrganizationQuestions readCheckout(Path checkout, IdentitySource identities) throws IOException;

    /**
     * Answers the last state kept, fetching nothing. <strong>No security check may rest on this
     * answer.</strong>
     *
     * @return The answers, or empty when no usable record is kept.
     * @throws IOException When the record cannot be read.
     */
    Optional<OrganizationQuestions> last() throws IOException;

    /**
     * Reads the checked kept value and its timestamp, without waiting for a fetch.
     *
     * @return The value, or empty when the record fails its checks or is absent.
     * @throws IOException When it cannot be read.
     */
    Optional<Checked> lastChecked() throws IOException;
}
