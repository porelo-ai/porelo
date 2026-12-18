package org.fuin.porelo.app.project;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A repository the person's credential reaches, judged fit to be shown and to start from.
 *
 * @param instance The instance's address.
 * @param adapter The adapter that read it.
 * @param fullName Owner and name.
 * @param https Its https address.
 * @param ssh Its ssh address, or {@code null} where the forge gives none.
 * @param defaultBranch Its default branch, or {@code null} where the forge says it is empty.
 * @param isPrivate Whether it is private.
 * @param push Whether the credential may push there, or {@code null} where the forge did not say.
 */
public record ForgeRepository(
        String instance,
        String adapter,
        String fullName,
        String https,
        @Nullable String ssh,
        @Nullable String defaultBranch,
        boolean isPrivate,
        @Nullable Boolean push) {

    /**
     * Returns the repository as the wire has it.
     *
     * @return Its fields, an absent one left out.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("instance", instance);
        map.put("adapter", adapter);
        map.put("fullName", fullName);
        map.put("https", https);
        if (ssh != null) {
            map.put("ssh", ssh);
        }
        if (defaultBranch != null) {
            map.put("defaultBranch", defaultBranch);
        }
        map.put("private", isPrivate);
        if (push != null) {
            map.put("push", push);
        }
        return map;
    }
}
