package org.fuin.porelo.supervisor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.jspecify.annotations.Nullable;

/**
 * A reader of a made-up format for the proxy's tests: an answer carries {@code input=N}, {@code
 * cache=N}, {@code output=N}, {@code model=NAME}, {@code tool=NAME}, {@code cost=D}, the end mark
 * {@code usage-end} and the error mark {@code usage-error}, in any block. It records what it was
 * asked, so a test sees what the proxy handed over.
 */
final class NeutralReader implements UsageReader {

    /** One call as the proxy made it. */
    record Call(String target, String request, boolean stream, List<String> events) {}

    final List<Call> calls = new ArrayList<>();

    private static final Pattern MODEL_ASKED = Pattern.compile("\"model\"\\s*:\\s*\"([^\"]+)\"");

    @Override
    public synchronized @Nullable AnswerUsage read(
            String target,
            String request,
            boolean stream,
            List<String> events,
            int status,
            java.util.Map<String, String> headers) {
        calls.add(new Call(target, request, stream, List.copyOf(events)));
        final String text = String.join("\n", events);
        if (!text.contains("usage-")) {
            return null;
        }
        final Map<String, Long> tools = new LinkedHashMap<>();
        final Matcher tool = Pattern.compile("tool=([A-Za-z0-9_]+)").matcher(text);
        while (tool.find()) {
            tools.merge(tool.group(1), 1L, Long::sum);
        }
        final Matcher asked = MODEL_ASKED.matcher(request);
        final Matcher cost = Pattern.compile("cost=([0-9.]+)").matcher(text);
        return new AnswerUsage(
                "neutral",
                asked.find() ? asked.group(1) : null,
                text(text, "model"),
                count(text, "input"),
                count(text, "cache"),
                null,
                count(text, "output"),
                null,
                List.of("input", "cacheRead", "output"),
                tools,
                cost.find() ? Map.of("cost", cost.group(1)) : Map.of(),
                text(text, "stop"),
                text.contains("usage-end"),
                text.contains("usage-error"),
                null,
                null);
    }

    private static @Nullable Long count(String text, String key) {
        final Matcher found = Pattern.compile(key + "=([0-9]+)").matcher(text);
        Long last = null;
        while (found.find()) {
            last = Long.valueOf(found.group(1));
        }
        return last;
    }

    private static @Nullable String text(String text, String key) {
        final Matcher found = Pattern.compile("\\b" + key + "=([A-Za-z0-9_.-]+)").matcher(text);
        String last = null;
        while (found.find()) {
            last = found.group(1);
        }
        return last;
    }
}
