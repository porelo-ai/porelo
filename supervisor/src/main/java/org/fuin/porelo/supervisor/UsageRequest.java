package org.fuin.porelo.supervisor;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.UsageDeclaration;
import org.fuin.porelo.agent.api.UsageRewrite;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * The request as observed for usage, and the rewrite its agent's declaration asks for.
 *
 * @param body What goes upstream.
 * @param plain The body as sent upstream, its content coding undone; empty when it is not read.
 * @param asked Whether a rewrite changed the request.
 * @param rewritten Whether the bytes sent differ from the bytes received.
 */
record UsageRequest(byte[] body, byte[] plain, boolean asked, boolean rewritten) {

    /**
     * Tells whether the declaration observes a request target: its path, query left out, ends with
     * one of the declared suffixes.
     *
     * @param declaration What the agent declared.
     * @param target The request target.
     * @return Whether it is observed.
     */
    static boolean matches(@Nullable UsageDeclaration declaration, String target) {
        if (declaration == null) {
            return false;
        }
        final String path = target.split("\\?", 2)[0];
        return declaration.paths().stream().anyMatch(path::endsWith);
    }

    /**
     * Tells whether a request is observed: a POST to a declared path. Reading a stored answer back
     * bills nothing.
     *
     * @param declaration What the agent declared.
     * @param method The request method.
     * @param target The request target.
     * @return Whether it is observed.
     */
    static boolean observes(@Nullable UsageDeclaration declaration, String method, String target) {
        return method.equals("POST") && matches(declaration, target);
    }

    static UsageRequest prepare(
            String method,
            String target,
            byte[] body,
            @Nullable String coding,
            @Nullable UsageDeclaration declaration) {
        if (declaration == null || !matches(declaration, target)) {
            return new UsageRequest(body, new byte[0], false, false);
        }
        byte[] plain = body;
        try {
            final String path = target.split("\\?", 2)[0];
            final List<UsageRewrite> rewrites =
                    method.equals("POST")
                            ? declaration.rewrite().stream()
                                    .filter(each -> path.endsWith(each.pathSuffix()))
                                    .toList()
                            : List.of();
            // Long contexts pass the parser's bound in ordinary work, and a request left to the
            // agent goes uncounted, so only one that may be rewritten is read up to the broker's.
            final int bound = rewrites.isEmpty() ? UsageReading.LIMIT : VaultProxy.WHOLE_LIMIT;
            // As the broker reads the header when it assesses a request.
            final String encoding =
                    coding == null
                            ? ""
                            : java.util.Arrays.stream(coding.split(","))
                                    .map(part -> part.strip().toLowerCase(java.util.Locale.ROOT))
                                    .filter(part -> !part.isEmpty() && !part.equals("identity"))
                                    .collect(java.util.stream.Collectors.joining(","));
            if (!encoding.isEmpty()) {
                try (InputStream in =
                        switch (encoding) {
                            case "gzip", "x-gzip" ->
                                    new java.util.zip.GZIPInputStream(
                                            new ByteArrayInputStream(body));
                            case "deflate" ->
                                    new java.util.zip.InflaterInputStream(
                                            new ByteArrayInputStream(body));
                            case "zstd" ->
                                    new io.airlift.compress.v3.zstd.ZstdInputStream(
                                            new ByteArrayInputStream(body));
                            default -> InputStream.nullInputStream();
                        }) {
                    plain = in.readNBytes(bound + 1);
                }
            }
            if (plain.length > bound) {
                return new UsageRequest(body, new byte[0], false, false);
            }
            if (rewrites.isEmpty()) {
                return new UsageRequest(body, plain, false, false);
            }
            if (!(Json.parseDecimals(new String(plain, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> root)) {
                return new UsageRequest(body, plain, false, false);
            }
            Map<String, Object> changed = copy(root);
            boolean any = false;
            for (final UsageRewrite rewrite : rewrites) {
                if (rewrite.whenStream() && !Boolean.TRUE.equals(root.get("stream"))) {
                    continue;
                }
                any |= apply(changed, rewrite.set());
            }
            // Every value asked for is there already: nothing is gained by writing it anew.
            if (!any) {
                return new UsageRequest(body, plain, false, false);
            }
            final byte[] written = Json.write(changed).getBytes(StandardCharsets.UTF_8);
            return new UsageRequest(written, written, true, true);
        } catch (java.io.IOException | RuntimeException | StackOverflowError ex) {
            // A usage request is optional; the original bytes still belong to the provider.
            return new UsageRequest(body, new byte[0], false, false);
        }
    }

    /**
     * Sets the members of one rewrite.
     *
     * @return Whether anything changed; {@code false} also when the path crosses a value that is no
     *     object, which is then left as it is.
     */
    private static boolean apply(Map<String, Object> root, Map<String, Object> set) {
        boolean changed = false;
        for (final Map.Entry<String, Object> member : set.entrySet()) {
            final String[] keys = member.getKey().split("\\.", -1);
            Map<String, Object> at = root;
            boolean reached = true;
            for (int i = 0; i < keys.length - 1; i++) {
                final Object next = at.get(keys[i]);
                if (next == null) {
                    final Map<String, Object> made = new LinkedHashMap<>();
                    at.put(keys[i], made);
                    at = made;
                    changed = true;
                } else if (next instanceof Map<?, ?> map) {
                    final Map<String, Object> copied = copy(map);
                    at.put(keys[i], copied);
                    at = copied;
                } else {
                    reached = false;
                    break;
                }
            }
            if (!reached) {
                continue;
            }
            final String last = keys[keys.length - 1];
            if (!at.containsKey(last)
                    || !Json.write(at.get(last)).equals(Json.write(member.getValue()))) {
                at.put(last, member.getValue());
                changed = true;
            }
        }
        return changed;
    }

    private static Map<String, Object> copy(Map<?, ?> source) {
        final Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }
}
