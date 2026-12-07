package org.fuin.porelo.organization.gittree;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.organization.Organization;

/** A host card's services as an answer names them. */
public final class TreeServices {

    private TreeServices() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a card's services: one the card does not list is not there, never a port nobody
     * listens on.
     *
     * @param card The card.
     * @return One row of {@code name}, {@code port} and {@code opens} for each, in the card's
     *     order.
     */
    public static List<Map<String, Object>> of(final Organization.Card card) {
        final List<Map<String, Object>> services = new ArrayList<>();
        for (final Organization.Service each : card.services()) {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", each.name());
            row.put("port", each.port());
            row.put("opens", each.opens());
            services.add(row);
        }
        return services;
    }
}
