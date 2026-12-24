package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

/** Tests for the {@code mcp} section of a project file, which allows a task an MCP endpoint. */
class McpEndpointTest {

    private static final String HEAD =
            "project:\n  name: \"p\"\n  security_class: \"guarded\"\nimage:\n  from:"
                    + " \"ubuntu:24.04\"\n";

    private static Optional<McpEndpoint> read(final String section) {
        return ProjectReader.endpoint(new StringReader(HEAD + section), "project.yml");
    }

    @Test
    void aFileWithoutTheSectionAllowsNoEndpoint() {
        assertThat(read("")).isEmpty();
    }

    @Test
    void aSectionNamingItsMethodsAndAgentsTakesTheDefaultLimits() {
        final McpEndpoint endpoint =
                read("mcp:\n  methods: [\"List\", \"Start\", \"Stop\"]\n  agents:\n    alpha:\n")
                        .orElseThrow();

        assertThat(endpoint.methods()).containsExactly("List", "Start", "Stop");
        assertThat(endpoint.tasks()).isEqualTo(6);
        assertThat(endpoint.minutes()).isEqualTo(240);
        assertThat(endpoint.agents()).isEqualTo(Map.of("alpha", List.of()));
    }

    @Test
    void theSignatureForAServiceIsTheFilesToAllowAndOffWithoutIt() {
        final String section = "mcp:\n  methods: [\"List\"]\n  agents:\n    alpha:\n";

        assertThat(read(section).orElseThrow().signed()).as("absent").isEmpty();
        assertThat(read(section + "signed: []\n").orElseThrow().signed()).isEmpty();
        assertThat(read(section + "signed: [svc-a, audit-log]\n").orElseThrow().signed())
                .containsExactly("svc-a", "audit-log");
        assertThat(read(section + "signed: [svc-a]\n").orElseThrow().signsFor("svc-a")).isTrue();
        assertThat(read(section + "signed: [svc-a]\n").orElseThrow().signsFor("other")).isFalse();
        assertThat(ProjectReader.schema().get("")).contains("signed");
        assertThat(ProjectReader.schema().get("mcp"))
                .doesNotContain("signed")
                .doesNotContain("plan" + "ner");
    }

    @Test
    void whatAFileReleasesOfAServiceIsReadKindByKind() {
        final McpEndpoint endpoint =
                read("""
                        signed: [svc-a, svc-b]
                        tools:
                          svc-a:
                            tools: [getStory]
                            patterns: ["set.*"]
                            access: read
                            resources:
                              patterns: ["stories/.*"]
                            sampling: true
                        """)
                        .orElseThrow();

        assertThat(endpoint.releases())
                .as("a listed service without an entry releases nothing")
                .containsOnlyKeys("svc-a");
        assertThat(endpoint.releases().get("svc-a"))
                .isEqualTo(
                        new ToolRelease(
                                new ToolRelease.Entries(List.of("getStory"), List.of("set.*")),
                                ToolRelease.Access.READ,
                                new ToolRelease.Entries(List.of(), List.of("stories/.*")),
                                ToolRelease.Entries.NONE,
                                true));
        assertThat(read("signed: [svc-a]\n").orElseThrow().releases()).isEmpty();
    }

    @Test
    void aReleaseThatCannotHoldIsRefusedNamingItsKey() {
        final Map<String, String> refused =
                Map.ofEntries(
                        Map.entry("svc-b:\n    access: read", "'tools.svc-b'"),
                        Map.entry("svc-a:", "'tools.svc-a' releases nothing"),
                        Map.entry("svc-a:\n    tools: []", "'tools.svc-a.tools' lists nothing"),
                        Map.entry("svc-a:\n    tools: [a, a]", "names 'a' twice"),
                        Map.entry("svc-a:\n    tools: [\" \"]", "has an empty entry"),
                        Map.entry("svc-a:\n    patterns: [\"set(\"]", "no regular expression"),
                        Map.entry("svc-a:\n    access: admin", "is read or write"),
                        Map.entry("svc-a:\n    prompts: {}", "'tools.svc-a.prompts' releases"),
                        Map.entry("svc-a:\n    resource: x", "'tools.svc-a.resource'"),
                        Map.entry("svc-a:\n    sampling: often", "is true or false"));
        refused.forEach(
                (entry, message) ->
                        assertThatThrownBy(() -> read("signed: [svc-a]\ntools:\n  " + entry + "\n"))
                                .as(entry)
                                .isInstanceOf(ProjectException.class)
                                .hasMessageContaining(message));
        assertThatThrownBy(() -> read("tools:\n  svc-a:\n    access: read\n"))
                .as("no 'signed' at all")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'signed' does not list");
    }

    @Test
    void aFileWithSignedAndNoMcpSectionIsValidAndItsEndpointSignsForTheListedServiceAlone() {
        final McpEndpoint endpoint = read("signed: [svc-a]\n").orElseThrow();

        assertThat(endpoint.signed()).containsExactly("svc-a");
        assertThat(endpoint.signsFor("svc-a")).isTrue();
        assertThat(endpoint.signsFor("service-a")).as("a service not listed").isFalse();
        assertThat(endpoint.methods()).as("no method of its own").isEmpty();
        assertThat(endpoint.agents()).isEmpty();
        assertThat(read("signed: []\n")).as("nothing listed, no endpoint").isEmpty();
    }

    @Test
    void mcpMethodsAndAgentsAreRequiredOnlyInsideTheMcpSection() {
        assertThat(read("signed: [svc-a]\n")).isPresent();
        assertThatThrownBy(() -> read("mcp:\n  tasks: 2\nsigned: [svc-a]\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.methods' is required");
    }

    @Test
    void aServiceNameOfAnotherShapeOrNamedTwiceIsRefusedNamingTheKey() {
        for (final String bad :
                new String[] {
                    "[Ledger]",
                    "[1ledger]",
                    "[led_ger]",
                    "[\"\"]",
                    "[svc-a, svc-a]",
                    "[" + "a".repeat(33) + "]",
                    "svc-a"
                }) {
            assertThatThrownBy(() -> read("signed: " + bad + "\n"))
                    .as(bad)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("'signed'");
        }
        assertThat(read("signed: [" + "a".repeat(32) + "]\n")).isPresent();
    }

    @Test
    void signedInsideTheMcpSectionIsRefusedNamingTheKey() {
        final String section = "mcp:\n  methods: [\"List\"]\n  agents:\n    alpha:\n";

        assertThatThrownBy(() -> read(section + "  signed: [svc-a]\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp." + "signed'")
                .hasMessageContaining("no longer a setting");
    }

    @Test
    void aRemovedKeyOfTheSectionIsRefusedNamingIt() {
        final String key = "plan" + "ner";
        assertThatThrownBy(
                        () ->
                                read(
                                        "mcp:\n  methods: [\"List\"]\n  agents:\n    alpha:\n"
                                                + "  "
                                                + key
                                                + ": true\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp." + key + "'");
    }

    @Test
    void aSectionNamingNoAgentIsRefused() {
        // Which agents a started task may use is the file's to say: Porelo names no agent itself.
        assertThatThrownBy(() -> read("mcp:\n  methods: [\"Start\"]\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.agents' is required");
    }

    @Test
    void eachLimitIsTheFilesWhenItSaysOne() {
        final McpEndpoint endpoint =
                read("mcp:\n  methods: [\"Start\"]\n  tasks: 2\n  minutes: 30\n"
                                + "  agents:\n    alpha:\n    other: [\"small\", \"large\"]\n")
                        .orElseThrow();

        assertThat(endpoint.tasks()).isEqualTo(2);
        assertThat(endpoint.minutes()).isEqualTo(30);
        assertThat(endpoint.agents())
                .isEqualTo(Map.of("alpha", List.of(), "other", List.of("small", "large")));
        assertThat(endpoint.allows("alpha", null))
                .as("an agent named alone takes any model")
                .isTrue();
        assertThat(endpoint.allows("alpha", "whatever")).isTrue();
        assertThat(endpoint.allows("other", "small")).isTrue();
        assertThat(endpoint.allows("other", "medium")).isFalse();
        assertThat(endpoint.allows("other", null))
                .as("an agent whose models are listed is started with one of them named")
                .isFalse();
        assertThat(endpoint.allows("third", null)).isFalse();
    }

    @Test
    void aSectionWithoutMethodsIsRefused() {
        assertThatThrownBy(() -> read("mcp:\n  tasks: 2\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.methods' is required");
        assertThatThrownBy(() -> read("mcp:\n  methods: []\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.methods' is required");
    }

    @Test
    void aValueThatAllowsNothingOrIsNoMethodNameIsRefused() {
        assertThatThrownBy(() -> read("mcp:\n  methods: [\"Start\"]\n  tasks: 0\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.tasks'");
        assertThatThrownBy(() -> read("mcp:\n  methods: [\"Start\"]\n  minutes: 0\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.minutes'");
        assertThatThrownBy(() -> read("mcp:\n  methods: [\"org.fuin.porelo.Tasks1.Start\"]\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.methods'")
                .hasMessageContaining("without the interface");
        assertThatThrownBy(() -> read("mcp:\n  methods: [\"Start\"]\n  agents:\n    alpha: []\n"))
                .as("an empty list of models would allow the agent nothing")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.agents.alpha'");
        assertThatThrownBy(
                        () -> read("mcp:\n  methods: [\"Start\"]\n  agents:\n    Not_An_Agent:\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp.agents.Not_An_Agent'");
        assertThatThrownBy(() -> read("mcp:\n  methods: [\"Start\"]\n  method: [\"List\"]\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("did you mean 'methods'");
    }

    @Test
    void aRepositorysOwnFileCannotAllowAnEndpoint() {
        assertThatThrownBy(
                        () ->
                                org.fuin.porelo.core.project.file.RepositorySettings.read(
                                        new StringReader(HEAD),
                                        "project.yml",
                                        null,
                                        List.of(
                                                new org.fuin.porelo.core.project.file
                                                        .RepositorySettings.Layer(
                                                        "porelo.yml of shop",
                                                        "mcp:\n  methods: [\"Start\"]\n"))))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'mcp' is the project's to say, not a repository's");
    }

    @Test
    void theSchemaDescribesEveryKeyOfTheSection() {
        assertThat(ProjectReader.schema())
                .containsEntry("mcp", List.of("agents", "methods", "minutes", "tasks"));
        assertThat(ProjectReader.openSections()).contains("mcp.agents");
        assertThat(ProjectReader.keys())
                .filteredOn(key -> key.section().equals("mcp") && key.name().equals("tasks"))
                .singleElement()
                .satisfies(key -> assertThat(key.defaultValue()).isEqualTo("6"));
        assertThat(ProjectReader.keys())
                .filteredOn(key -> key.section().equals("mcp") && key.name().equals("minutes"))
                .singleElement()
                .satisfies(key -> assertThat(key.defaultValue()).isEqualTo("240"));
    }

    @Test
    void theSectionIsWrittenBackAsItWasRead() {
        final String text =
                HEAD
                        + "mcp:\n  methods: [\"Start\"]\n  agents:\n    alpha:\n"
                        + "    other: [\"small\"]\n  tasks: 2\n";
        final var file =
                org.fuin.porelo.core.project.file.ProjectFileReader.read(
                        new StringReader(text), "project.yml");
        final String written = org.fuin.porelo.core.project.file.ProjectFileWriter.write(file);
        assertThat(
                        org.fuin.porelo.core.project.file.ProjectFileReader.read(
                                        new StringReader(written), "again.yml")
                                .mcp())
                .isEqualTo(file.mcp());
    }
}
