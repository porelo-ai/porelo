package org.fuin.porelo.daemon;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.events.Event;
import org.fuin.porelo.contracts.daemon.events.EventsAnswer;
import org.fuin.porelo.contracts.daemon.events.EventsRequest;
import org.fuin.porelo.contracts.daemon.events.EventsRoutes;
import org.fuin.porelo.contracts.daemon.events.EventsServer;
import org.fuin.porelo.contracts.daemon.events.Operation;
import org.fuin.porelo.contracts.daemon.events.VerifyEventsAnswer;
import org.fuin.porelo.contracts.daemon.events.VerifyEventsRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;

/** Reads the account's event log and checks it. */
final class EventMethods implements EventsServer {

    private final PoreloContext context;

    private EventMethods(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     */
    static void add(final DaemonContracts contracts, final PoreloContext context) {
        final EventMethods methods = new EventMethods(context);
        contracts.<Operation>add(
                guard ->
                        EventsRoutes.of(
                                methods,
                                operation ->
                                        switch (operation) {
                                            case EVENTS -> Allowed.OWNER_OR_TASK;
                                            case VERIFY_EVENTS -> Allowed.OWNER;
                                        },
                                guard));
    }

    @Override
    public EventsAnswer events(final Call<EventsRequest> call) {
        final String since = call.request().since();
        final Instant from;
        try {
            from = since == null ? null : Instant.parse(since);
        } catch (DateTimeParseException ex) {
            throw new Failed("since takes an instant such as 2026-10-28T03:00:00Z");
        }
        final List<Map<String, Object>> lines;
        try {
            lines = EventLog.of(context).entries(from);
        } catch (IOException ex) {
            throw failed(ex);
        }
        return new EventsAnswer(lines.stream().map(EventMethods::event).toList());
    }

    @Override
    public VerifyEventsAnswer verifyEvents(final Call<VerifyEventsRequest> call) {
        final EventLog.Verification found;
        try {
            found = EventLog.of(context).verify();
        } catch (IOException ex) {
            throw failed(ex);
        }
        return VerifyEventsAnswer.builder()
                .holds(found.holds())
                .lines(found.lines())
                .firstBroken(found.firstBroken())
                .notAnchored(found.notAnchored().stream().map(Integer::longValue).toList())
                .missing(found.missing())
                .anchorRead(found.anchorRead())
                .beforeAnchor(found.beforeAnchor())
                .build();
    }

    /** A line of the log, which is kept in a file; a field it lacks reads as {@code ""}. */
    private static Event event(final Map<String, Object> line) {
        return Event.builder()
                .at(text(line, "at"))
                .kind(text(line, "kind"))
                .project(text(line, "project"))
                .task(text(line, "task"))
                .detail(text(line, "detail"))
                .hash(text(line, "hash"))
                .previous(text(line, "previous"))
                .build();
    }

    private static String text(final Map<String, Object> line, final String field) {
        return line.get(field) instanceof String text ? text : "";
    }

    private static Failed failed(final IOException ex) {
        return new Failed(FileFailure.said("the event log cannot be read", ex));
    }
}
