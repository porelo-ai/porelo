package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.contracts.adapter.agent.Definition;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link AgentRecords}: Porelo's types and the contract's records hold the same members.
 */
class AgentRecordsTest {

    /** Everything a definition can declare, but for what excludes it, which {@link #URL} has. */
    private static final String FULL =
            """
            {"name":"example","label":"Example","binary":"example-cli",
             "gitIdentity":{"name":"Example","email":"noreply@example.com"},
             "headless":{"promptFlag":"-p","modelFlag":"--model","maxTurnsFlag":"--max-turns",
               "verboseFlag":"--verbose","outputFormatFlags":["--json"]},
             "supportsResume":true,"resumeFlag":"--resume","openingFlag":"--open",
             "tokenEnvironment":{"_default":"EXAMPLE_KEY"},
             "packaged":[{"source":"/usr/lib/example","target":"/opt/example"}],
             "provider":{"dialect":"native","default":"first","endpoint":"url",
               "socketEnvironment":"EXAMPLE_SOCKET","addsPath":false,"knows":["first"]},
             "allowedDomains":["api.example.com"],"refusedDomains":["ads.example.com"],
             "configDirectory":"~/.example","loginArguments":["login"],
             "loginDocumentation":"https://example.com/login","loginFlow":"paste-code",
             "subagents":"count","sandboxedArguments":["--no-sandbox"],
             "instructionArguments":["--instructions","{file}"],
             "commitTrailerArguments":["/usr/local/bin/example-trailer","--trailer"],
             "models":{"first":[{"id":"big","name":"Big"}]},
             "effort":{"arguments":["--effort","{effort}"],"values":["low","high"]},
             "atRest":{"shows":["ready"],"lacks":["working"]},
             "wakeCommand":["/usr/bin/agent-cli","take","{line}"],
             "grants":[{"provider":"first","hosts":{"api.example.com":"client-1"},"owner":"Example"}],
             "readyMarker":"ready","readyWithinSeconds":7,
             "waiting":{"screen":[{"contains":"Allow?","inLastLines":3,"for":"an approval"}],
               "notItsScreen":[{"contains":"$ ","inLastLines":1,"for":"a shell"}],
               "lastMessage":{"record":{"type":"message"},"text":"text",
                 "part":{"record":{"type":"text"},"text":"text"}}},
             "sessionIds":{"record":{"type":"session"},"key":"id","directory":".example/sessions",
               "suffix":".jsonl","fileRecord":{"type":"head"},"fileKey":"id"},
             "version":"1.2.3",
             "artifacts":[
               {"url":"https://example.com/a","sha256":"%s","target":"/usr/local/bin/a",
                "mode":"0755","unverified":false,"license":"MIT","owner":"root"},
               {"url":"https://example.com/b","target":"/home/agent/b","mode":"0644",
                "unverified":true,"reason":"made anew at each request","owner":"agent"}],
             "installAsRoot":["echo root"],"installAsAgent":["echo agent"],
             "usage":{"paths":["/v1/messages","/v1/chat"],"headers":["retry-after"],
               "rewrite":[{"pathSuffix":"/v1/chat","whenStream":true,"set":{"a.b":true}}]}}
            """
                    .formatted("a".repeat(64));

    /** What {@link #FULL} excludes. */
    private static final String URL =
            """
            {"name":"example","label":"Example","binary":"example-cli",
             "gitIdentity":{"name":"Example","email":"noreply@example.com"},
             "headless":{"promptFlag":"-p"},
             "provider":{"dialect":"example","default":"first","endpoint":"url",
               "baseUrlEnvironment":"EXAMPLE_URL","addsPath":true,
               "dialects":{"second":{"baseUrlEnvironment":"SECOND_URL","addsPath":false}}}}
            """;

    private static Definition sent(final String json) {
        return Definition.read(Json.parseExact(json)).orThrow();
    }

    @Test
    void everyMemberOfTheContractsDefinitionSurvivesPorelosType() {
        // Harm: a member the contract gains is never read, and an agent's declaration has no
        // effect that anybody notices.
        final List<Definition> all = List.of(sent(FULL), sent(URL));

        assertThat(unset(all, "definition")).as("the fixture sets every member").isEmpty();
        assertThat(AgentRecords.definition(AgentRecords.definition(sent(FULL))))
                .isEqualTo(sent(FULL));
    }

    @Test
    void aDefinitionThatNamesASocketOrNoEndpointIsRefusedWithItsReason() {
        // Harm: the task starts, and its agent waits at a socket that is not there.
        final Definition socket =
                sent(FULL.replace("\"endpoint\":\"url\"", "\"endpoint\":\"socket\""));
        final Definition none = sent(FULL.replace("\"endpoint\":\"url\",", ""));

        assertThatThrownBy(() -> AgentRecords.definition(socket))
                .isInstanceOf(AgentException.class)
                .hasMessageStartingWith("its package is older than this Porelo ")
                .hasMessageContaining("Update the agent's package.");
        assertThatThrownBy(() -> AgentRecords.definition(none))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("'provider.endpoint' is missing")
                .hasMessageContaining("declare 'url'");
    }

    @Test
    void everyMemberOfPorelosDefinitionSurvivesTheContracts() {
        final AgentDefinition full = AgentRecords.definition(sent(FULL));
        final AgentDefinition url = AgentRecords.definition(sent(URL));

        assertThat(unset(List.of(full, url), "definition"))
                .as("the fixture fills every member")
                .isEmpty();
        for (final AgentDefinition each : List.of(full, url)) {
            assertThat(DefinitionDocuments.read(DefinitionDocuments.write(each))).isEqualTo(each);
        }
    }

    @Test
    void everyMemberOfAnEndAToolEventAFindingAndACredentialCrosses() {
        final AgentEnd end = new AgentEnd(true, "it broke", AgentEnd.PROVIDER, 402);
        final ToolEvent event =
                new ToolEvent(
                        0,
                        "id",
                        ToolEvent.Phase.END,
                        "Task",
                        ToolEvent.Kind.SUB_AGENT,
                        "make",
                        true,
                        "job",
                        "2026-11-11T10:00:00Z",
                        "name",
                        "parent",
                        5L,
                        new ToolEvent.Usage(1L, 2L, 3L, 4L, 5L));
        final Finding finding =
                new Finding(
                        Finding.What.SIGN_IN,
                        "/home/x",
                        Finding.SignedIn.SIGNED_IN,
                        true,
                        "first",
                        Finding.Kind.API_KEY);
        final Credential credential =
                new Credential("api-key", "value", Map.of("account", "a"), "first");
        final ContainerFile file = new ContainerFile("/home/agent/x", "content", true);

        assertThat(
                        unset(
                                List.of(
                                        AgentRecords.ended(end),
                                        AgentRecords.toolEvents(List.of(event)),
                                        AgentRecords.findings(List.of(finding)),
                                        AgentRecords.credential(Optional.of(credential)),
                                        AgentRecords.files(List.of(file))),
                                "answer"))
                .as("a member of the contract nothing fills")
                .isEmpty();
        assertThat(AgentRecords.ended(AgentRecords.ended(end))).isEqualTo(end);
        assertThat(AgentRecords.toolEvents(AgentRecords.toolEvents(List.of(event)), 1))
                .containsExactly(event);
        assertThat(AgentRecords.findings(AgentRecords.findings(List.of(finding))))
                .containsExactly(finding);
        assertThat(AgentRecords.credential(AgentRecords.credential(Optional.of(credential))))
                .contains(credential);
        assertThat(AgentRecords.files(AgentRecords.files(List.of(file)))).containsExactly(file);
    }

    @Test
    void everyMemberOfAnAnswersUsageCrosses() {
        final AnswerUsage usage =
                new AnswerUsage(
                        "format",
                        "asked",
                        "answered",
                        1L,
                        2L,
                        3L,
                        4L,
                        1L,
                        List.of("input"),
                        Map.of("read", 1L),
                        Map.of("usd", "0.1"),
                        "stop",
                        true,
                        true,
                        true,
                        "2026-11-11T10:00:00Z");

        assertThat(unset(AgentRecords.usage(usage), "usage")).isEmpty();
        assertThat(AgentRecords.usage(AgentRecords.usage(usage))).isEqualTo(usage);
    }

    /**
     * The members no value given leaves set, at every depth; of several values one that sets a
     * member is enough, since some members exclude each other.
     */
    private static Set<String> unset(final Object value, final String place) {
        final Set<String> all = new TreeSet<>();
        final Set<String> set = new TreeSet<>();
        members(value, place, all, set);
        all.removeAll(set);
        return all;
    }

    private static void members(
            final Object value, final String place, final Set<String> all, final Set<String> set) {
        final List<Object> values = new ArrayList<>();
        if (value instanceof Collection<?> list) {
            values.addAll(list);
        } else if (value instanceof Map<?, ?> map) {
            values.addAll(map.values());
        } else if (value instanceof Record record) {
            for (final RecordComponent component : record.getClass().getRecordComponents()) {
                final String name = record.getClass().getSimpleName() + "." + component.getName();
                all.add(name);
                try {
                    component.getAccessor().setAccessible(true);
                    final Object member = component.getAccessor().invoke(record);
                    if (member != null
                            && !(member instanceof Collection<?> list && list.isEmpty())
                            && !(member instanceof Map<?, ?> map && map.isEmpty())) {
                        set.add(name);
                        members(member, name, all, set);
                    }
                } catch (ReflectiveOperationException ex) {
                    throw new AssertionError(name, ex);
                }
            }
        }
        values.forEach(each -> members(each, place, all, set));
    }
}
