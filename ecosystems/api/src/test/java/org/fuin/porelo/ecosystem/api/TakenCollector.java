package org.fuin.porelo.ecosystem.api;

import java.net.URI;
import java.util.Map;
import org.fuin.porelo.wire.CollectorRule;

/** Takes any collector's address, as a program that starts an adapter brings a rule of its own. */
public final class TakenCollector implements CollectorRule {

    @Override
    public URI collector(final Map<String, String> settings) {
        return URI.create(settings.get("OTEL_EXPORTER_OTLP_ENDPOINT"));
    }
}
