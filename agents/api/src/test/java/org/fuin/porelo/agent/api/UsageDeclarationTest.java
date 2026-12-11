package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests for the static declaration of which requests porelo observes and how it rewrites them. */
class UsageDeclarationTest {

    private static final String MINIMAL =
            """
            name: example
            binary: example-cli
            git_identity:
              name: Example
              email: noreply@example.com
            headless:
              prompt_flag: "-p"
            """;

    private static AgentDefinition read(String yaml) {
        return AgentDefinitionReader.read(new StringReader(yaml), "test.yaml");
    }

    private static final UsageDeclaration DECLARED =
            new UsageDeclaration(
                    List.of("/v1/example", ":stream"),
                    List.of(
                            new UsageRewrite(
                                    "/v1/example",
                                    true,
                                    Map.of("options.include_usage", Boolean.TRUE))),
                    List.of());

    @Test
    void aFileDeclaresPathsAndRewrites() {
        final AgentDefinition definition =
                read(
                        MINIMAL
                                + """
                usage:
                  paths: [/v1/example, ":stream"]
                  rewrite:
                    - path_suffix: /v1/example
                      when_stream: true
                      set:
                        options.include_usage: true
                """);

        assertThat(definition.usage()).isEqualTo(DECLARED);
    }

    @Test
    void anAgentThatDeclaresNothingObservesNothing() {
        assertThat(read(MINIMAL).usage()).as("null: no request is observed").isNull();
    }

    @Test
    void aDeclarationCrossesTheWireAndComesBackEqual() {
        final AgentDefinition declared = read(MINIMAL).withUsage(DECLARED);

        assertThat(AgentDefinitionJson.read(AgentDefinitionJson.write(declared)).usage())
                .isEqualTo(DECLARED);
        assertThat(AgentDefinitionJson.write(read(MINIMAL))).doesNotContainKey("usage");
    }

    @Test
    void declaredHeadersCrossTheWireAndComeBackEqual() {
        final UsageDeclaration withHeaders =
                new UsageDeclaration(
                        DECLARED.paths(), DECLARED.rewrite(), List.of("retry-after", "x-reset"));
        final AgentDefinition declared = read(MINIMAL).withUsage(withHeaders);

        assertThat(AgentDefinitionJson.read(AgentDefinitionJson.write(declared)).usage())
                .isEqualTo(withHeaders);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "usage: [a]",
                "usage:\n  paths: [v1/example]",
                "usage:\n  paths: [/a, /a]",
                "usage:\n  paths: [/a]\n  other: 1",
                "usage:\n  paths: [/a?x=1]",
                "usage:\n  paths: [/a]\n  rewrite: x",
                "usage:\n  paths: [/a]\n  rewrite:\n    - path_suffix: /b\n      set: {k: 1}",
                "usage:\n  paths: [/a]\n  rewrite:\n    - path_suffix: /a\n      set: {}",
                "usage:\n  paths: [/a]\n  rewrite:\n    - path_suffix: /a\n      set: {'a..b': 1}",
                "usage:\n  paths: [/a]\n  rewrite:\n    - path_suffix: /a\n      when_stream: yes please\n      set: {k: 1}",
                "usage:\n  paths: [/a]\n  rewrite:\n    - path_suffix: /a\n      set: {k: null}",
            })
    void aMalformedDeclarationIsRefusedNamingItsFile(String section) {
        assertThatThrownBy(() -> read(MINIMAL + section + "\n"))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("test.yaml");
    }

    @Test
    void moreThanTheMostPathsAreRefused() {
        final List<String> paths = new ArrayList<>();
        for (int i = 0; i <= UsageDeclaration.MOST_PATHS; i++) {
            paths.add("/p" + i);
        }
        assertThatThrownBy(() -> new UsageDeclaration(paths, List.of(), List.of()))
                .isInstanceOf(AgentException.class);
    }

    /** A YamlAgent reading its usage from its file. */
    static final class InFile extends YamlAgent {
        InFile() {
            super("usage-in-file");
        }

        @Override
        public AdapterDescription describe() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> headlessCommand(RunRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    /** A YamlAgent declaring its usage in code, its file declaring none. */
    static final class InCode extends YamlAgent {
        InCode() {
            super("usage-in-code", DECLARED);
        }

        @Override
        public AdapterDescription describe() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> headlessCommand(RunRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    /** A YamlAgent declaring its usage in both places. */
    static final class InBoth extends YamlAgent {
        InBoth() {
            super("usage-in-file", DECLARED);
        }

        @Override
        public AdapterDescription describe() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> headlessCommand(RunRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void anAgentTakesItsDeclarationFromItsFileOrItsCode() {
        assertThat(new InFile().definition().usage().paths())
                .containsExactly("/v1/messages", ":generate");
        assertThat(new InCode().definition().usage()).isEqualTo(DECLARED);
    }

    @Test
    void aDeclarationInTheFileAndInCodeIsRefusedNamingTheAgent() {
        assertThatThrownBy(InBoth::new)
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("usage-in-file");
    }

    @Test
    void aPathSuffixIsBoundedAndHoldsNoBlankControlCharacterQueryOrFragment() {
        final String longest = "/" + "a".repeat(UsageDeclaration.MOST_PATH_LENGTH - 1);
        assertThat(new UsageDeclaration(List.of(longest), List.of(), List.of()).paths())
                .containsExactly(longest);
        for (final String bad :
                List.of(
                        longest + "a",
                        "",
                        "/a b",
                        "/a\tb",
                        "/a\u007fb",
                        "/a?b",
                        "/a#b",
                        "a/b",
                        "a:b")) {
            assertThatThrownBy(() -> new UsageDeclaration(List.of(bad), List.of(), List.of()))
                    .as("'%s'", bad.length() > 20 ? bad.substring(0, 20) + "..." : bad)
                    .isInstanceOf(AgentException.class);
        }
    }

    @Test
    void aRewriteValueMayBeAnyJsonValueButNullAndItsKeysAreNamed() {
        assertThat(
                        new UsageRewrite(
                                        "/a",
                                        false,
                                        Map.of(
                                                "n",
                                                1L,
                                                "s",
                                                "x",
                                                "l",
                                                List.of(1L),
                                                "m",
                                                Map.of("k", 2L)))
                                .set())
                .hasSize(4);
        assertThatThrownBy(() -> new UsageRewrite("/a", false, Map.of(".a", 1L)))
                .isInstanceOf(AgentException.class);
        assertThatThrownBy(() -> new UsageRewrite("/a", false, Map.of("a.", 1L)))
                .isInstanceOf(AgentException.class);
    }

    @Test
    void headersAreKeptInLowerCaseAndReadFromTheFile() {
        assertThat(
                        new UsageDeclaration(
                                        List.of("/v1/example"),
                                        List.of(),
                                        List.of(
                                                "Anthropic-RateLimit-Unified-Status",
                                                "retry-after"))
                                .headers())
                .containsExactly("anthropic-ratelimit-unified-status", "retry-after");
        assertThat(
                        read(MINIMAL
                                        + "usage:\n"
                                        + "  paths: [/v1/example]\n"
                                        + "  headers: [x-limit-reset]\n")
                                .usage()
                                .headers())
                .containsExactly("x-limit-reset");
    }

    @Test
    void aHeaderThatCanCarryACredentialOrASessionIsRefused() {
        for (final String refused :
                List.of(
                        "Authorization",
                        "proxy-authorization",
                        "cookie",
                        "Set-Cookie",
                        "x-api-key",
                        "x-goog-api-key",
                        "x-session-token",
                        "bad name",
                        "")) {
            assertThatThrownBy(
                            () -> new UsageDeclaration(List.of("/a"), List.of(), List.of(refused)))
                    .as(refused)
                    .isInstanceOf(AgentException.class);
        }
        assertThatThrownBy(
                        () ->
                                new UsageDeclaration(
                                        List.of("/a"),
                                        List.of(),
                                        List.of("retry-after", "Retry-After")))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("twice");
    }
}
