package org.fuin.porelo.app.account;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * An adapter's description as Porelo answers and prints it: the describe's own members, each
 * service with its version as two numbers, {@code version} and, above 0, {@code minor}.
 */
public final class AdapterRows {

    private AdapterRows() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a description's row.
     *
     * @param description The description.
     * @return Its members.
     */
    public static Map<String, Object> of(final AdapterDescription description) {
        final Map<String, Object> row = new LinkedHashMap<>(description.asMap());
        row.put("services", services(description));
        return row;
    }

    /**
     * Returns the rows of a description's services.
     *
     * @param description The description.
     * @return One row for each service, in its order.
     */
    public static List<Map<String, Object>> services(final AdapterDescription description) {
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (final AdapterDescription.Service service : description.services()) {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", service.name());
            row.put("contract", service.contract());
            row.put("version", service.version());
            if (service.minor() > 0) {
                row.put("minor", service.minor());
            }
            row.put("functions", service.functions());
            row.put("credentialKinds", service.credentialKinds());
            rows.add(row);
        }
        return rows;
    }
}
