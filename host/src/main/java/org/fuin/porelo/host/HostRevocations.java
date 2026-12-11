package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Finishes pending local and forge locks, retaining intent until every owed step succeeds. */
final class HostRevocations {
    /**
     * How long a person's user manager, and the runtime directory logind made for it, may take to
     * go after the manager's stop.
     */
    static final Duration SETTLE = Duration.ofSeconds(30);

    /** How long until a manager on its way down is looked at again. */
    private static final Duration SETTLE_POLL = Duration.ofMillis(200);

    private final HostFiles files;
    private final ProjectRuntime runtime;
    private final HostStarts starts;

    HostRevocations(HostFiles files, ProjectRuntime runtime) {
        this.files = files;
        this.runtime = runtime;
        this.starts = new HostStarts(files, runtime, java.time.Clock.systemUTC());
    }

    @FunctionalInterface
    private interface Action {
        void run() throws IOException;
    }

    private static void attempt(List<HostRefusal> errors, Action action) {
        try {
            action.run();
        } catch (HostRefusal error) {
            errors.add(error);
        } catch (IOException ex) {
            errors.add(
                    new HostRefusal(
                            73, "cannot read or change the host's files during revocation"));
        }
    }

    /**
     * Finishes every pending lock, and sets the reason lock of every finished one whose account
     * lacks it, as one locked before the hold was kept; a second pass changes nothing.
     */
    List<String> retry(Map<String, HostRecords.Person> records) {
        final List<String> errors = new ArrayList<>();
        for (var entry : records.entrySet()) {
            try {
                if (entry.getValue().pending()) {
                    lock(entry.getKey(), entry.getValue(), records);
                } else if (entry.getValue().locked()) {
                    held(entry.getKey());
                }
            } catch (HostRefusal error) {
                errors.add(entry.getKey() + ": " + error.getMessage());
            }
        }
        return errors;
    }

    /** Writes and reads back the reason lock of a person's hold, under the starts lock. */
    private void held(String user) {
        try {
            starts.change(user, java.util.Set.of(HostStarts.LOCK), java.util.Set.of());
        } catch (IOException ex) {
            throw new HostRefusal(
                    73, "cannot take the host's starts lock (" + ex.getMessage() + ")");
        }
    }

    /** Sets the hold, answering why it could not be, or {@code null} when it stands. */
    private @org.jspecify.annotations.Nullable HostRefusal hold(String user) {
        try {
            held(user);
            return null;
        } catch (HostRefusal error) {
            return new HostRefusal(
                    error.exitCode(),
                    "unattended starts are not held ("
                            + error.getMessage()
                            + "), so the person's tasks were not stopped through porelo");
        }
    }

    private void local(List<String> arguments, int... accepted) {
        runtime.require(arguments.getFirst());
        runtime.command(arguments, accepted);
    }

    /**
     * Locks a person under the starts lock: their hold's reason lock first, before anything is
     * stopped, so no unattended start runs while their manager is brought up to stop their tasks. A
     * hold that cannot be written is tried again after their sessions end; when it still cannot be,
     * their manager is not started, everything else is removed and the lock stays pending.
     */
    void lock(String user, HostRecords.Person record, Map<String, HostRecords.Person> records) {
        try {
            starts.serialized(
                    () -> {
                        locking(user, record, records);
                        return Boolean.TRUE;
                    });
        } catch (HostStarts.Unavailable ex) {
            // A lock that cannot be had never keeps a person's access: everything else goes, the
            // hold counts as not set, so no manager starts, and the lock stays pending.
            locking(user, record, records);
        } catch (IOException ex) {
            throw new HostRefusal(73, "cannot take the host's starts lock");
        }
    }

    /**
     * Stops a held person's tasks: their manager kept up by linger while {@code porelo task stop
     * --all} runs as them, then their hold set again and read back, since their own processes ran
     * meanwhile and could have rewritten it, then linger disabled and the manager stopped as
     * before, and waited for until it is inactive and the runtime directory it brought is gone
     * again. The caller has set and read back the hold; a person whose hold failed never comes
     * here, so no manager is started for them.
     *
     * @param user The person.
     * @param account The person's account.
     * @param locking Whether this is the lock step's stop: the account's expiry is lifted for it
     *     and set again after, and the hold set again is {@value HostStarts#LOCK}; otherwise the
     *     hold set again is what is due, {@value HostStarts#DOWN} while the host is down.
     * @param errors Where each failed step is added.
     * @return Whether a step after the stop failed: setting the expiry again, disabling linger,
     *     stopping the manager or waiting until the person's state is as before: the manager
     *     inactive, and their runtime directory gone where it was absent before the manager's
     *     start.
     */
    boolean stopHeld(
            String user,
            ProjectRuntime.Account account,
            boolean locking,
            List<HostRefusal> errors) {
        final int[] after = {0};
        attempt(
                errors,
                () -> {
                    if (!runtime.available("porelo")) {
                        return;
                    }
                    if (locking) {
                        runtime.require(
                                "runuser", "env", "porelo", "usermod", "systemctl", "loginctl");
                    } else {
                        runtime.require("runuser", "env", "porelo", "systemctl", "loginctl");
                    }
                    final boolean runtimeAbsent =
                            !Files.exists(runtimeDirectory(account), LinkOption.NOFOLLOW_LINKS);
                    try {
                        if (locking) {
                            runtime.command(List.of("usermod", "--expiredate", "", user));
                        }
                        // Kept up by linger while the tasks stop: a person without a session
                        // or linger has the manager stopped by logind after its stop delay,
                        // and the stop of their tasks then times out.
                        runtime.command(List.of("loginctl", "enable-linger", user));
                        runtime.command(
                                List.of(
                                        "systemctl",
                                        "start",
                                        "user@" + account.uid() + ".service"));
                        runtime.command(
                                runtime.switched(
                                        runtime.required(user),
                                        List.of("porelo", "task", "stop", "--all")));
                        // Set again and read back before the last stop: the person's own
                        // processes ran meanwhile and could have rewritten it.
                        if (locking) {
                            held(user);
                        } else {
                            starts.due(user, false);
                        }
                    } finally {
                        final int failures = errors.size();
                        if (locking) {
                            attempt(
                                    errors,
                                    () -> local(List.of("usermod", "--expiredate", "1", user)));
                        }
                        attempt(errors, () -> local(List.of("loginctl", "disable-linger", user)));
                        final int stopping = errors.size();
                        attempt(
                                errors,
                                () ->
                                        local(
                                                List.of(
                                                        "systemctl",
                                                        "stop",
                                                        "user@" + account.uid() + ".service")));
                        if (errors.size() == stopping) {
                            // The stop returns while the manager may still be going down, and
                            // logind removes the runtime directory after it: a command of the
                            // person's run meanwhile finds their runtime half gone.
                            attempt(errors, () -> settled(user, account, runtimeAbsent));
                        }
                        after[0] = errors.size() - failures;
                    }
                });
        return after[0] != 0;
    }

    private Path runtimeDirectory(ProjectRuntime.Account account) {
        return files.path("/run/user/" + account.uid());
    }

    /**
     * Waits until a person's state is as before their manager was started for the stop: the manager
     * inactive or failed, and their runtime directory gone where it was absent before. Bounded by
     * {@link #SETTLE} under the machines factor, looked at again after {@link #SETTLE_POLL} under
     * the polling factor.
     *
     * @param user The person.
     * @param account The person's account.
     * @param runtimeAbsent Whether their runtime directory was absent before the manager's start.
     * @throws HostRefusal Naming the person and what is left, when it is not so within the time.
     */
    private void settled(String user, ProjectRuntime.Account account, boolean runtimeAbsent) {
        final String unit = "user@" + account.uid() + ".service";
        final Path directory = runtimeDirectory(account);
        final long until = System.nanoTime() + runtime.limits().machines(SETTLE).toNanos();
        while (true) {
            final String state =
                    runtime.command(List.of("systemctl", "is-active", unit), 0, 3).strip();
            final boolean stopped = state.equals("inactive") || state.equals("failed");
            final boolean gone =
                    !runtimeAbsent || !Files.exists(directory, LinkOption.NOFOLLOW_LINKS);
            if (stopped && gone) {
                return;
            }
            final long remaining = until - System.nanoTime();
            if (remaining <= 0) {
                throw new HostRefusal(
                        69,
                        stopped
                                ? "the runtime directory /run/user/"
                                        + account.uid()
                                        + " of "
                                        + user
                                        + " is still there after the stop of their manager"
                                : "the user manager of "
                                        + user
                                        + " ("
                                        + unit
                                        + ") is still "
                                        + (state.matches("[a-z-]{1,32}") ? state : "not inactive")
                                        + " after its stop");
            }
            try {
                Thread.sleep(
                        Duration.ofNanos(
                                Math.min(
                                        remaining,
                                        runtime.limits().polling(SETTLE_POLL).toNanos())));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new HostRefusal(
                        69,
                        "interrupted while waiting for the user manager of " + user + " to stop");
            }
        }
    }

    private void locking(
            String user, HostRecords.Person record, Map<String, HostRecords.Person> records) {
        final var account = runtime.find(user);
        final List<HostRefusal> errors = new ArrayList<>();
        HostRefusal unheld = account == null ? null : hold(user);
        attempt(errors, () -> files.writePerson(user, record.locked(), true));
        attempt(errors, () -> files.remove("/etc/ssh/authorized_keys/" + user));
        attempt(errors, () -> local(List.of("gpasswd", "--delete", user, "porelo-people"), 0, 3));
        attempt(
                errors,
                () -> {
                    files.remove("/etc/tmpfiles.d/porelo-person-" + user + ".conf");
                    files.removeDelivery(user, runtime);
                });
        if (account != null) {
            // A locked person does not linger: logind would bring their manager back at the next
            // boot.
            attempt(errors, () -> local(List.of("loginctl", "disable-linger", user)));
            attempt(errors, () -> local(List.of("loginctl", "terminate-user", user), 0, 1));
            attempt(
                    errors,
                    () ->
                            local(
                                    List.of(
                                            "systemctl",
                                            "stop",
                                            "user@" + account.uid() + ".service")));
            attempt(errors, () -> local(List.of("usermod", "--lock", "--expiredate", "1", user)));
            if (unheld != null) {
                // The person's processes are gone now, and with them a lock one of them held.
                unheld = hold(user);
            }
            if (unheld != null) {
                errors.add(unheld);
            }
        }
        final boolean localRemoved = errors.isEmpty();
        records.put(
                user,
                new HostRecords.Person(record.members(), localRemoved, true, record.lockedOn()));
        attempt(errors, () -> files.writePerson(user, localRemoved, true));
        attempt(errors, () -> runtime.lock(user, () -> files.removeDelivery(user, runtime)));
        if (account != null && localRemoved && stopHeld(user, account, true, errors)) {
            records.put(
                    user, new HostRecords.Person(record.members(), false, true, record.lockedOn()));
            attempt(errors, () -> files.writePerson(user, false, true));
        }
        if (!errors.isEmpty()) {
            throw new HostRefusal(
                    errors.getFirst().exitCode(),
                    String.join(
                            "; ",
                            errors.stream()
                                    .map(error -> String.valueOf(error.getMessage()))
                                    .toList()));
        }
        try {
            files.writePerson(user, true, false);
        } catch (IOException ex) {
            throw new HostRefusal(73, "cannot read or change the host's files");
        }
        records.put(user, new HostRecords.Person(record.members(), true, false, record.lockedOn()));
    }
}
