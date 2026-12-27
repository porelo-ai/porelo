package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.RecordLending;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;

/**
 * A person's credential records a task is lent: what a run asks for, and what a stopped task's
 * broker was started with. In both cases the loan's token is had once before anything of the task
 * is made or started.
 */
final class TaskLoans {

    /** The broker's option that says what one of its credentials is lent from and for. */
    static final String OPTION = "--loan";

    /**
     * Why a loan cannot be used.
     *
     * @param name The credential's name in the task.
     * @param locked Whether the vault is shut, so that opening it may be enough.
     * @param why What to say, with what to run.
     */
    record Refused(String name, boolean locked, String why) {

        /** Returns the refusal of a start that asked for the loan, before anything is made. */
        StartResult.Refused start() {
            return new StartResult.Refused(
                    locked ? StartRefusal.VAULT_LOCKED : StartRefusal.CREDENTIAL_REFUSED,
                    List.of(why, "nothing was created"),
                    false);
        }
    }

    private TaskLoans() {}

    /**
     * Returns the credentials of a run that are no loans.
     *
     * @param credentials What the run names, by name.
     * @return The others.
     */
    static Map<String, String> withoutLoans(final Map<String, String> credentials) {
        final Map<String, String> others = new LinkedHashMap<>(credentials);
        others.values().removeIf(RecordLoan::asked);
        return others;
    }

    /**
     * Says why one of the loans a run asks for cannot be used.
     *
     * @param lending Finds and checks the records.
     * @param credentials What the run names, by name.
     * @return The refusal, or {@code null} when every one can.
     */
    static @Nullable Refused refusal(
            final RecordLending lending, final Map<String, String> credentials) {
        for (final Map.Entry<String, String> each : credentials.entrySet()) {
            if (!RecordLoan.asked(each.getValue())) {
                continue;
            }
            final Refused refused = refused(each.getKey(), () -> usable(lending, each.getValue()));
            if (refused != null) {
                return refused;
            }
        }
        return null;
    }

    /**
     * Finds the loan of an instance and has its token once.
     *
     * @param lending Finds and checks the records.
     * @param instance The instance as a run names it.
     * @return The loan.
     * @throws CredentialRefusal When it cannot be used.
     */
    static RecordLoan usable(final RecordLending lending, final String instance) {
        final RecordLoan loan = lending.find(instance);
        lending.token(loan);
        return loan;
    }

    /**
     * Says why a stopped task's loans cannot be used again as they were made: one that is not
     * recorded with what it is lent for is never lent.
     *
     * @param context The machine.
     * @param helpers The helpers the task's start recorded.
     * @param records The directory of the task's records.
     * @return The refusal, or {@code null} when every one can, or there is none.
     */
    static @Nullable Refused recordedRefusal(
            final PoreloContext context, final TaskHelpers helpers, final Path records) {
        final RecordLending lending = RecordLending.of(context);
        final Map<String, String> loans = recorded(helpers);
        for (final Map.Entry<String, String> each : loans.entrySet()) {
            final Refused refused =
                    refused(each.getKey(), () -> lending.token(RecordLoan.read(each.getValue())));
            if (refused != null) {
                return refused;
            }
        }
        for (final Map.Entry<String, String> held : held(records).entrySet()) {
            if (RecordLoan.asked(held.getValue()) && !loans.containsKey(held.getKey())) {
                return new Refused(
                        held.getKey(),
                        false,
                        "credential '"
                                + held.getKey()
                                + "' was lent for "
                                + held.getValue()
                                + ", and its record of what for is gone, so nothing is lent to it;"
                                + " start a new task");
            }
        }
        return null;
    }

    /** Says why a use of the credential of this name is refused, or {@code null}. */
    static @Nullable Refused refused(final String name, final Runnable use) {
        try {
            use.run();
            return null;
        } catch (final CredentialRefusal ex) {
            return new Refused(
                    name,
                    RecordLending.VAULT_LOCKED.equals(ex.outcome()),
                    said(name, ex.getMessage()));
        } catch (final CredentialException | VaultException ex) {
            return new Refused(name, false, said(name, ex.getMessage()));
        }
    }

    private static String said(final String name, final @Nullable String why) {
        return "credential '" + name + "': " + why;
    }

    /** The loans the recorded broker was started with, as written, by the credential's name. */
    private static Map<String, String> recorded(final TaskHelpers helpers) {
        final Map<String, String> loans = new LinkedHashMap<>();
        for (final TaskHelpers.Helper helper : helpers.helpers()) {
            if (!CredentialWiring.BROKER.equals(helper.name())) {
                continue;
            }
            final List<String> command = helper.command();
            for (int at = 0; at + 1 < command.size(); at++) {
                if (OPTION.equals(command.get(at))) {
                    final String[] loan = command.get(at + 1).split("=", 2);
                    loans.put(loan[0], loan.length == 2 ? loan[1] : "");
                }
            }
        }
        return loans;
    }

    /** What the task was recorded to hold, by name, each with its destination or instance. */
    private static Map<String, String> held(final Path records) {
        final Path file = records.resolve(TaskInventory.CREDENTIALS_FILE);
        final Map<String, String> held = new LinkedHashMap<>();
        if (!java.nio.file.Files.isRegularFile(file)) {
            return held;
        }
        try {
            if (Json.parse(java.nio.file.Files.readString(file)) instanceof Map<?, ?> named) {
                named.forEach(
                        (name, destination) ->
                                held.put(String.valueOf(name), String.valueOf(destination)));
            }
        } catch (final java.io.IOException | RuntimeException ex) {
            org.fuin.porelo.core.process.CalledOff.passOn(ex);
            // The broker's own command is what lends; this only finds one that says too little.
        }
        return held;
    }
}
