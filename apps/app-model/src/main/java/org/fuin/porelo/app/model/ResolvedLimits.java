package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a task on one repository may consume, and where each key came from.
 *
 * <p>What a task may consume is the project's alone, so {@code memoryFrom} and its two siblings say
 * {@code project} - which covers both a value the project file wrote and Porelo's own default,
 * which this side cannot tell apart today.
 *
 * @param memory Value for the memory limit, or "" for no limit.
 * @param cpus Value for the CPU limit, or "" for no limit.
 * @param pids Process limit.
 * @param memoryFrom Which block the memory limit came from.
 * @param cpusFrom Which block the CPU limit came from.
 * @param pidsFrom Which block the process limit came from.
 */
public record ResolvedLimits(
        String memory, String cpus, int pids, String memoryFrom, String cpusFrom, String pidsFrom) {

    /**
     * Returns this as plain values.
     *
     * @return The limits.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("memory", memory);
        map.put("cpus", cpus);
        map.put("pids", pids);
        map.put("memoryFrom", memoryFrom);
        map.put("cpusFrom", cpusFrom);
        map.put("pidsFrom", pidsFrom);
        return map;
    }
}
