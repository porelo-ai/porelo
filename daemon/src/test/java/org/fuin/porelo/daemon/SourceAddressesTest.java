package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** No answer a task gets says where a source lies, however deep the answer holds it. */
class SourceAddressesTest {

    private static final String SECRET = "marker-private";

    @Test
    void aTasksRowKeepsItsSourcesWithoutWhereTheyLie() {
        final Map<String, Object> answer =
                SourceAddresses.hidden(
                        Map.of(
                                "tasks",
                                List.of(
                                        Map.of(
                                                "name",
                                                "t",
                                                "address",
                                                "kept",
                                                "checkoutMade",
                                                Map.of("path", "/home/" + SECRET),
                                                "sources",
                                                List.of(
                                                        Map.of(
                                                                "directory",
                                                                "lib",
                                                                "address",
                                                                SECRET,
                                                                "push",
                                                                Map.of(
                                                                        "directory",
                                                                        "lib",
                                                                        "address",
                                                                        SECRET,
                                                                        "state",
                                                                        "pushed")))))));

        assertThat(answer.toString()).doesNotContain(SECRET);
        final Map<?, ?> row = (Map<?, ?>) ((List<?>) answer.get("tasks")).getFirst();
        assertThat(row.get("address")).as("another field of that name").isEqualTo("kept");
        final Map<?, ?> source = (Map<?, ?>) ((List<?>) row.get("sources")).getFirst();
        assertThat(source.get("address")).isEqualTo("");
        assertThat(((Map<?, ?>) source.get("push")).get("state")).isEqualTo("pushed");
    }

    @Test
    void noTextRepeatsAnAddressTheAnswerHolds() {
        final Map<String, Object> answer =
                SourceAddresses.hidden(
                        Map.of(
                                "detail",
                                "'lib' from /srv/" + SECRET + ": it cannot be read",
                                "sources",
                                List.of(
                                        Map.of(
                                                "directory",
                                                "lib",
                                                "outcome",
                                                "UNREADABLE",
                                                "address",
                                                "/srv/" + SECRET,
                                                "detail",
                                                "nothing at /srv/" + SECRET))));

        assertThat(answer.toString()).doesNotContain(SECRET);
        assertThat(answer.get("detail")).isEqualTo("'lib' from its address: it cannot be read");
    }

    @Test
    void aStartsLineNamesNoAddressTheStartKnows() throws Exception {
        final List<Map<String, Object>> sent = new java.util.ArrayList<>();
        final org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies =
                new org.fuin.porelo.wire.varlink.VarlinkServer.Replies() {
                    @Override
                    public void more(final Map<String, Object> parameters) {
                        sent.add(parameters);
                    }

                    @Override
                    public void last(final Map<String, Object> parameters) {
                        sent.add(parameters);
                    }

                    @Override
                    public boolean streaming() {
                        return true;
                    }

                    @Override
                    public boolean open() {
                        return true;
                    }
                };

        SourceAddresses.hidden(replies, () -> List.of("/srv/" + SECRET))
                .more(Map.of("line", "source         lib from /srv/" + SECRET));

        assertThat(sent).containsExactly(Map.of("line", "source         lib from its address"));
    }

    @Test
    void whereTheContractLetsTheAddressBeAbsentItIs() {
        assertThat(
                        SourceAddresses.hidden(
                                Map.of("directory", "lib", "address", SECRET, "outcome", "READY")))
                .containsOnlyKeys("directory", "outcome");
        assertThat(
                        SourceAddresses.hidden(
                                Map.of(
                                        "directory",
                                        "lib",
                                        "address",
                                        SECRET,
                                        "addressFrom",
                                        "kept")))
                .containsOnlyKeys("directory");
    }
}
