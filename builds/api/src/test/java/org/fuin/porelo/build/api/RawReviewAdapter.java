package org.fuin.porelo.build.api;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * A forge adapter the tests start that writes its answers by hand, so it can answer what no {@link
 * ReviewReader} built on the server could: an answer that is not JSON, a page past its bound, facts
 * no record holds, an error with a null field.
 *
 * <p>It describes itself as the adapter {@code fake} serving both services. Every other answer is
 * chosen by the call's key - a post's document, a page's cursor, a pull request's address, a branch
 * - from {@link #ANSWERS}; a key it does not know is answered with {@code not-json}.
 */
public final class RawReviewAdapter {

    /** A text past every bound a cursor or field has. */
    static final String LONG = "x".repeat(300);

    /** A decision time as the contract writes one. */
    private static final String TIME = "2026-11-20T10:15:30Z";

    /** Each key's answer: its parameters and, for a refusal, its error. */
    static final Map<String, String> ANSWERS =
            Map.ofEntries(
                    Map.entry(
                            "huge",
                            Json.write(
                                    Map.of(
                                            "parameters",
                                            Map.of(
                                                    "document",
                                                    "y"
                                                            .repeat(
                                                                    ReviewProtocol.MOST_PAGE_BYTES
                                                                            + 1))))),
                    Map.entry(
                            "long-cursor",
                            Json.write(
                                    Map.of(
                                            "parameters",
                                            Map.of("document", "{}", "cursor", LONG)))),
                    Map.entry(
                            "control-cursor",
                            Json.write(
                                    Map.of(
                                            "parameters",
                                            Map.of("document", "{}", "cursor", "a\nb")))),
                    Map.entry("thread-empty", thread("")),
                    Map.entry("thread-letters", thread("abc")),
                    Map.entry("thread-65", thread("1".repeat(65))),
                    Map.entry("thread-missing", "{\"parameters\":{}}"),
                    Map.entry(
                            "field-null",
                            "{\"error\":\"NotInProfile\"," + "\"parameters\":{\"field\":null}}"),
                    Map.entry(
                            "field-long",
                            Json.write(
                                    Map.of(
                                            "error",
                                            "NotInProfile",
                                            "parameters",
                                            Map.of("field", LONG)))),
                    Map.entry(
                            "outcome-unknown",
                            "{\"error\":\"WriteOutcomeUnknown\"," + "\"parameters\":{}}"),
                    Map.entry("evil", url("http://evil.example/o/n/pull/1")),
                    Map.entry("file", url("file:///etc/passwd")),
                    Map.entry("blank", url(" ")),
                    Map.entry("number", "{\"parameters\":{\"url\":7}}"),
                    Map.entry("dots", url("https://forge.example/o/../pull/1")),
                    Map.entry(
                            "https://forge.example/o/n/pull/1",
                            facts("https://user:pass@forge.example/o/n", "open", null, null)),
                    Map.entry(
                            "https://forge.example/o/n/pull/2",
                            facts("https://forge.example/o/n\ninjected", "open", null, null)),
                    Map.entry(
                            "https://forge.example/o/n/pull/3",
                            facts("https://forge.example/o/n", "merged", "main\nstatus: ok", TIME)),
                    Map.entry(
                            "https://forge.example/o/n/pull/4",
                            facts("https://forge.example/o/n", "merged", "main..x", TIME)),
                    Map.entry(
                            "https://forge.example/o/n/pull/5",
                            facts("https://forge.example/o/n", "pending", null, TIME)),
                    Map.entry(
                            "https://forge.example/o/n/pull/6",
                            facts("https://forge.example/o/n", "open", null, TIME)),
                    Map.entry(
                            "https://forge.example/o/n/pull/7",
                            facts("https://forge.example/o/n", "merged", "main", null)),
                    Map.entry(
                            "https://forge.example/o/n/pull/8",
                            facts("https://forge.example/o/n", "closed", null, "2026-11-20")));

    /** The member of each call whose value is the answer's key. */
    private static final Map<String, String> MEMBERS =
            Map.of(
                    ReviewProtocol.POST, "document",
                    ReviewProtocol.COMMENTS, "cursor",
                    ReviewProtocol.PULL_REQUEST, "url",
                    ReviewProtocol.PULL_REQUEST_OF, "branch");

    /** What it describes itself as. */
    private static final AdapterDescription DESCRIBE =
            AdapterDescription.of(
                    "fake",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            "read",
                            "comment",
                            "thread-open",
                            "thread-resolve"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"));

    private RawReviewAdapter() {}

    private static String thread(final String thread) {
        return Json.write(Map.of("parameters", Map.of("thread", thread)));
    }

    private static String url(final String url) {
        return Json.write(Map.of("parameters", Map.of("url", url)));
    }

    private static String facts(
            final String repository,
            final String state,
            final String merged,
            final String decidedAt) {
        final Map<String, Object> facts = new java.util.LinkedHashMap<>();
        facts.put("repository", repository);
        facts.put("head", "a".repeat(40));
        facts.put("base", "b".repeat(40));
        facts.put("mergeBase", "c".repeat(40));
        facts.put("state", state);
        facts.put("approved", Boolean.FALSE);
        if (merged != null) {
            facts.put("mergeCommit", "d".repeat(40));
            facts.put("mergedHead", merged);
        }
        if (decidedAt != null) {
            facts.put("decidedAt", decidedAt);
        }
        return Json.write(Map.of("parameters", facts));
    }

    /**
     * Serves until the process is ended.
     *
     * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
     * @throws IOException When the socket cannot be served.
     */
    public static void main(final String[] arguments) throws IOException {
        ScriptedAdapter.run(
                arguments,
                DESCRIBE,
                server ->
                        server.otherwise(
                                (received, answering) -> {
                                    final String member =
                                            MEMBERS.getOrDefault(received.target(), "none");
                                    final String answer =
                                            ANSWERS.get(
                                                    String.valueOf(
                                                            received.document().get(member)));
                                    ScriptedAdapter.written(
                                            answering,
                                            answer == null ? "not-json" : Json.parseExact(answer));
                                }));
    }
}
