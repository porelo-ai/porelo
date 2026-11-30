package org.fuin.porelo.gate.review;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Streaming allowlist projection of raw scanner SARIF, used only inside the bounded worker. */
public final class ScannerSarifImport {
    /** Raw bytes, including ignored data and trailing whitespace. */
    public static final int MAX_BYTES = org.fuin.porelo.build.api.review.ScannerBounds.INPUT_BYTES;

    /** Runs across the report. */
    public static final int MAX_RUNS = org.fuin.porelo.build.api.review.ScannerBounds.RUNS;

    /** Results across all runs, including pass and suppressed results. */
    public static final int MAX_RESULTS = org.fuin.porelo.build.api.review.ScannerBounds.RESULTS;

    private static final JsonFactory FACTORY =
            JsonFactory.builder()
                    .streamReadConstraints(
                            StreamReadConstraints.builder()
                                    .maxNestingDepth(64)
                                    .maxTokenCount(1_000_000)
                                    .maxStringLength(16_384)
                                    .maxNameLength(128)
                                    .maxNumberLength(20)
                                    .build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
                    .build();

    private final Path root;
    private int results;

    private ScannerSarifImport(Path root) {
        this.root = root;
    }

    /**
     * Projects a report without constructing its JSON tree or binding the raw SARIF model.
     *
     * @param input Raw UTF-8, closed when reading ends.
     * @param root The verified canonical repository root.
     * @return Bounded projected runs; no profile has been published yet.
     * @throws ScannerRefused A fixed refusal without an input excerpt.
     */
    public static ScannerReport read(InputStream input, Path root) throws ScannerRefused {
        try (final var reader =
                        new InputStreamReader(
                                bounded(input),
                                StandardCharsets.UTF_8
                                        .newDecoder()
                                        .onMalformedInput(CodingErrorAction.REPORT)
                                        .onUnmappableCharacter(CodingErrorAction.REPORT));
                final JsonParser parser = FACTORY.createParser(reader)) {
            return new ScannerSarifImport(root).document(parser);
        } catch (ScannerRefused ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new ScannerRefused("json");
        }
    }

    /** Returns an independently bounded input stream for either side of the worker pipe. */
    public static InputStream bounded(InputStream input) {
        return new FilterInputStream(input) {
            private long count;

            @Override
            public int read() throws IOException {
                final int value = in.read();
                if (value >= 0 && ++count > MAX_BYTES) {
                    throw new ScannerRefused("input-bytes");
                }
                return value;
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) {
                    return 0;
                }
                final int read =
                        in.read(bytes, offset, (int) Math.min(length, MAX_BYTES - count + 1));
                if (read > 0 && (count += read) > MAX_BYTES) {
                    throw new ScannerRefused("input-bytes");
                }
                return read;
            }
        };
    }

    private ScannerReport document(JsonParser p) throws IOException {
        require(p.nextToken() == JsonToken.START_OBJECT);
        boolean version = false;
        boolean external = false;
        final List<ScannerReport.ScanRun> runs = new ArrayList<>();
        while (field(p)) {
            switch (p.currentName()) {
                case "version" -> version = "2.1.0".equals(text(p));
                case "runs" -> {
                    require(p.currentToken() == JsonToken.START_ARRAY);
                    while (p.nextToken() != JsonToken.END_ARRAY) {
                        if (runs.size() == MAX_RUNS) {
                            throw new ScannerRefused("runs");
                        }
                        runs.add(run(p));
                    }
                }
                case "externalPropertyFileReferences", "inlineExternalProperties" -> {
                    external = true;
                    p.skipChildren();
                }
                default -> p.skipChildren();
            }
        }
        require(version && !runs.isEmpty() && p.nextToken() == null);
        if (external) {
            for (int i = 0; i < runs.size(); i++) {
                final var run = runs.get(i);
                runs.set(
                        i,
                        new ScannerReport.ScanRun(
                                run.diagnostics(), run.inputResults(), Completeness.PARTIAL));
            }
        }
        return new ScannerReport(runs);
    }

    /** Advances from an object start or its preceding value to the next field's value. */
    private static boolean field(JsonParser p) throws IOException {
        final JsonToken next = p.nextToken();
        if (next == JsonToken.END_OBJECT) {
            return false;
        }
        require(next == JsonToken.FIELD_NAME);
        require(p.nextToken() != null);
        return true;
    }

    private ScannerReport.ScanRun run(JsonParser p) throws IOException {
        require(p.currentToken() == JsonToken.START_OBJECT);
        final List<Draft> drafts = new ArrayList<>();
        final List<String> artifacts = new ArrayList<>();
        final List<String> rules = new ArrayList<>();
        boolean hasResults = false;
        boolean success = false;
        boolean partial = false;
        int count = 0;
        while (field(p)) {
            switch (p.currentName()) {
                case "results" -> {
                    hasResults = true;
                    require(p.currentToken() == JsonToken.START_ARRAY);
                    while (p.nextToken() != JsonToken.END_ARRAY) {
                        if (++results > MAX_RESULTS) {
                            throw new ScannerRefused("results");
                        }
                        drafts.add(result(p, count++));
                    }
                }
                case "invocations" -> success = invocations(p);
                case "artifacts" -> artifacts(p, artifacts);
                case "tool" -> tool(p, rules);
                case "externalPropertyFileReferences", "inlineExternalProperties" -> {
                    partial = true;
                    p.skipChildren();
                }
                default -> p.skipChildren();
            }
        }
        final List<ScannerReport.Diagnostic> diagnostics = new ArrayList<>();
        for (final Draft d : drafts) {
            if (List.of("pass", "notApplicable", "informational").contains(d.kind)) {
                continue;
            }
            boolean withheld = !"fail".equals(d.kind);
            String rule = d.rule;
            if (rule.isEmpty() && d.ruleIndex >= 0 && d.ruleIndex < rules.size()) {
                rule = rules.get(d.ruleIndex);
            }
            if (rule.isBlank()
                    || rule.length() > 256
                    || CommentFields.lineCharacterRule(rule) != null) {
                rule = "unidentified-rule";
                withheld = true;
            }
            String body = d.body;
            if (!safeText(body)) {
                body = "Scanner diagnostic withheld: unsafe or missing plain text.";
                withheld = true;
            }
            String level = d.level;
            if (!List.of("error", "warning", "note").contains(level)) {
                level = "warning";
                withheld = true;
            }
            String uri = d.uri;
            if (uri.isEmpty() && d.artifact >= 0 && d.artifact < artifacts.size()) {
                uri = artifacts.get(d.artifact);
            }
            final String path = d.ambiguous ? null : ScannerPaths.relative(uri, root).orElse(null);
            final boolean anchored =
                    path != null && d.start > 0 && d.end >= d.start && (long) d.end - d.start < 100;
            if (!anchored) {
                withheld = true;
            }
            diagnostics.add(
                    new ScannerReport.Diagnostic(
                            rule,
                            level,
                            body,
                            anchored ? path : null,
                            d.start,
                            d.end,
                            d.index,
                            d.suppressed,
                            withheld));
            partial |= withheld;
        }
        return new ScannerReport.ScanRun(
                diagnostics,
                count,
                hasResults && success && !partial ? Completeness.COMPLETE : Completeness.PARTIAL);
    }

    private static boolean invocations(JsonParser p) throws IOException {
        require(p.currentToken() == JsonToken.START_ARRAY);
        boolean seen = false;
        boolean complete = true;
        while (p.nextToken() != JsonToken.END_ARRAY) {
            require(p.currentToken() == JsonToken.START_OBJECT);
            seen = true;
            boolean success = false;
            while (field(p)) {
                switch (p.currentName()) {
                    case "executionSuccessful" -> {
                        require(
                                p.currentToken() == JsonToken.VALUE_TRUE
                                        || p.currentToken() == JsonToken.VALUE_FALSE);
                        if (p.currentToken() == JsonToken.VALUE_FALSE) {
                            throw new ScannerRefused("execution-failed");
                        }
                        success = true;
                    }
                    case "toolExecutionNotifications", "toolConfigurationNotifications" ->
                            complete &= !notifications(p);
                    default -> p.skipChildren();
                }
            }
            complete &= success;
        }
        return seen && complete;
    }

    private static boolean notifications(JsonParser p) throws IOException {
        require(p.currentToken() == JsonToken.START_ARRAY);
        boolean error = false;
        while (p.nextToken() != JsonToken.END_ARRAY) {
            require(p.currentToken() == JsonToken.START_OBJECT);
            while (field(p)) {
                if ("level".equals(p.currentName()) && "error".equals(text(p))) {
                    error = true;
                }
                p.skipChildren();
            }
        }
        return error;
    }

    private static void artifacts(JsonParser p, List<String> artifacts) throws IOException {
        require(p.currentToken() == JsonToken.START_ARRAY);
        while (p.nextToken() != JsonToken.END_ARRAY) {
            require(p.currentToken() == JsonToken.START_OBJECT);
            String uri = "";
            while (field(p)) {
                if ("location".equals(p.currentName())) {
                    final Draft place = new Draft(0);
                    artifactLocation(p, place);
                    if (!place.ambiguous) {
                        uri = place.uri;
                    }
                } else {
                    p.skipChildren();
                }
            }
            artifacts.add(uri);
        }
    }

    private static void tool(JsonParser p, List<String> rules) throws IOException {
        require(p.currentToken() == JsonToken.START_OBJECT);
        while (field(p)) {
            if (!"driver".equals(p.currentName())) {
                p.skipChildren();
                continue;
            }
            require(p.currentToken() == JsonToken.START_OBJECT);
            while (field(p)) {
                if (!"rules".equals(p.currentName())) {
                    p.skipChildren();
                    continue;
                }
                require(p.currentToken() == JsonToken.START_ARRAY);
                while (p.nextToken() != JsonToken.END_ARRAY) {
                    require(p.currentToken() == JsonToken.START_OBJECT);
                    String id = "";
                    while (field(p)) {
                        if ("id".equals(p.currentName())) {
                            id = text(p);
                        } else {
                            p.skipChildren();
                        }
                    }
                    rules.add(id);
                }
            }
        }
    }

    private static Draft result(JsonParser p, int index) throws IOException {
        require(p.currentToken() == JsonToken.START_OBJECT);
        final Draft d = new Draft(index);
        while (field(p)) {
            switch (p.currentName()) {
                case "ruleId" -> d.rule = text(p);
                case "ruleIndex" -> d.ruleIndex = number(p);
                case "kind" -> d.kind = text(p);
                case "level" -> d.level = text(p);
                case "message" -> {
                    require(p.currentToken() == JsonToken.START_OBJECT);
                    while (field(p)) {
                        if ("text".equals(p.currentName())) {
                            d.body = text(p);
                        } else {
                            p.skipChildren();
                        }
                    }
                }
                case "suppressions" -> {
                    require(p.currentToken() == JsonToken.START_ARRAY);
                    while (p.nextToken() != JsonToken.END_ARRAY) {
                        d.suppressed = true;
                        p.skipChildren();
                    }
                }
                case "locations" -> locations(p, d);
                default -> p.skipChildren();
            }
        }
        return d;
    }

    private static void locations(JsonParser p, Draft d) throws IOException {
        require(p.currentToken() == JsonToken.START_ARRAY);
        int count = 0;
        while (p.nextToken() != JsonToken.END_ARRAY) {
            if (++count > 1) {
                d.ambiguous = true;
                p.skipChildren();
                continue;
            }
            require(p.currentToken() == JsonToken.START_OBJECT);
            while (field(p)) {
                if (!"physicalLocation".equals(p.currentName())) {
                    p.skipChildren();
                    continue;
                }
                require(p.currentToken() == JsonToken.START_OBJECT);
                while (field(p)) {
                    switch (p.currentName()) {
                        case "artifactLocation" -> artifactLocation(p, d);
                        case "region" -> {
                            require(p.currentToken() == JsonToken.START_OBJECT);
                            while (field(p)) {
                                switch (p.currentName()) {
                                    case "startLine" -> d.start = number(p);
                                    case "endLine" -> d.end = number(p);
                                    default -> p.skipChildren();
                                }
                            }
                        }
                        default -> p.skipChildren();
                    }
                }
            }
        }
        if (d.end == 0) {
            d.end = d.start;
        }
    }

    private static void artifactLocation(JsonParser p, Draft d) throws IOException {
        require(p.currentToken() == JsonToken.START_OBJECT);
        while (field(p)) {
            switch (p.currentName()) {
                case "uri" -> d.uri = text(p);
                case "index" -> d.artifact = number(p);
                case "uriBaseId" -> {
                    d.ambiguous = true;
                    p.skipChildren();
                }
                default -> p.skipChildren();
            }
        }
    }

    private static String text(JsonParser p) throws IOException {
        require(p.currentToken() == JsonToken.VALUE_STRING);
        return p.getText();
    }

    private static int number(JsonParser p) throws IOException {
        require(p.currentToken() == JsonToken.VALUE_NUMBER_INT);
        return p.getIntValue();
    }

    private static void require(boolean holds) throws ScannerRefused {
        if (!holds) {
            throw new ScannerRefused("json");
        }
    }

    private static boolean safeText(String text) {
        return !text.isBlank()
                && text.getBytes(StandardCharsets.UTF_8).length <= 8192
                && text.codePoints()
                        .allMatch(
                                c ->
                                        c == '\n'
                                                || c == '\t'
                                                || Character.getType(c) != Character.CONTROL
                                                        && Character.getType(c) != Character.FORMAT
                                                        && Character.getType(c)
                                                                != Character.SURROGATE
                                                        && Character.getType(c)
                                                                != Character.LINE_SEPARATOR
                                                        && Character.getType(c)
                                                                != Character.PARAGRAPH_SEPARATOR);
    }

    private static final class Draft {
        private final int index;
        private String rule = "";
        private int ruleIndex = -1;
        private String kind = "fail";
        private String level = "warning";
        private String body = "";
        private String uri = "";
        private int artifact = -1;
        private int start;
        private int end;
        private boolean ambiguous;
        private boolean suppressed;

        private Draft(int index) {
            this.index = index;
        }
    }
}
