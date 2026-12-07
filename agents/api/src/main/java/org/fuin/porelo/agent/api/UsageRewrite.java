package org.fuin.porelo.agent.api;

import java.util.Map;

/**
 * Sets JSON members of a POST request's object body before it goes upstream; the request is left as
 * it came when its body is no JSON object, is over the bound, or already holds every value set.
 *
 * @param pathSuffix The path suffix it applies to; one of the declaration's paths.
 * @param whenStream Whether it applies only to a body whose {@code stream} is {@code true}.
 * @param set The members to set, by dot-separated path of object keys (no empty key), with their
 *     values, which may be any JSON value; a missing object on the path is created. At least one.
 */
public record UsageRewrite(String pathSuffix, boolean whenStream, Map<String, Object> set) {

    /**
     * Checks the rewrite and keeps its own copy of {@code set}.
     *
     * @throws AgentException When the suffix is no path suffix, nothing is set, or a key path holds
     *     an empty key.
     */
    public UsageRewrite {
        UsageDeclaration.requirePathSuffix(pathSuffix);
        if (set.isEmpty()) {
            throw new AgentException("A usage rewrite of '" + pathSuffix + "' sets nothing");
        }
        for (final String path : set.keySet()) {
            for (final String key : path.split("\\.", -1)) {
                if (key.isEmpty()) {
                    throw new AgentException(
                            "A usage rewrite of '"
                                    + pathSuffix
                                    + "' sets a path with an empty key");
                }
            }
        }
        set = Map.copyOf(set);
    }
}
