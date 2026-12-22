package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.RecordReader;

/** Calls as the socket reads them, whose first fault is refused naming its place. */
final class ReadCalls {

    private ReadCalls() {}

    static <R extends WireRecord> R read(
            final RecordReader<R> reader, final Map<String, Object> fields) {
        final Reading<R> reading = reader.read(fields);
        if (reading.value() == null) {
            throw new BadRequest(reading.faults().getFirst().place());
        }
        return reading.value();
    }
}
