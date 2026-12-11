package org.fuin.porelo.host;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Finishes pending local and forge locks, retaining intent until every owed step succeeds. */
final class HostRevocations {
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
        if (account != null && localRemoved) {
            attempt(
                    errors,
                    () -> {
                        if (!runtime.available("porelo")) {
                            return;
                        }
                        runtime.require(
                                "runuser", "env", "porelo", "usermod", "systemctl", "loginctl");
                        try {
                            runtime.command(List.of("usermod", "--expiredate", "", user));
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
                            held(user);
                        } finally {
                            final int failures = errors.size();
                            attempt(
                                    errors,
                                    () -> local(List.of("usermod", "--expiredate", "1", user)));
                            attempt(
                                    errors,
                                    () -> local(List.of("loginctl", "disable-linger", user)));
                            attempt(
                                    errors,
                                    () ->
                                            local(
                                                    List.of(
                                                            "systemctl",
                                                            "stop",
                                                            "user@" + account.uid() + ".service")));
                            if (errors.size() != failures) {
                                records.put(
                                        user,
                                        new HostRecords.Person(
                                                record.members(), false, true, record.lockedOn()));
                                attempt(errors, () -> files.writePerson(user, false, true));
                            }
                        }
                    });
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
