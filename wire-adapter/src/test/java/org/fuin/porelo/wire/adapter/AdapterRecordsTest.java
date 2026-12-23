package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.adapter.DescribeAnswer;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.fuin.porelo.wire.adapter.AdapterRefused.Reason;
import org.fuin.porelo.wire.adapter.ForgeFacts.ApiAlias;
import org.fuin.porelo.wire.adapter.ForgeFacts.KnownHost;
import org.fuin.porelo.wire.adapter.ForgeFacts.RevocationHints;
import org.junit.jupiter.api.Test;

/** Tests for {@link AdapterRecords}: Porelo's describe and the contract's hold the same members. */
class AdapterRecordsTest {

    /** A description that declares everything there is to declare. */
    private static final AdapterDescription WHOLE =
            new AdapterDescription(
                    "acme",
                    List.of(
                            new Service(
                                    "review", "Review", 3, 1, List.of("read"), List.of("token"))),
                    List.of("https://git.acme.example/"),
                    new ForgeFacts(
                            List.of("ci/"),
                            List.of(new ApiAlias("forge.example", "api.forge.example")),
                            new RevocationHints(Map.of("Iv", "in the app list"), "in the settings"),
                            "settings/keys",
                            List.of(new KnownHost("raw.forge.example", "Forge raw")),
                            "<login>.keys",
                            "<owner>/<repository>/settings/keys",
                            "refs/pull/<number>/head",
                            "acme-token",
                            "Acme Forge"));

    @Test
    void everyMemberOfTheContractsDescribeIsFilledFromPorelos() {
        // Harm: a member the contract gains is never sent and never read, and nobody notices.
        assertThat(unset(AdapterRecords.answer(WHOLE), "describe")).isEmpty();
    }

    @Test
    void everyMemberOfPorelosDescribeSurvivesTheContracts() {
        assertThat(AdapterRecords.description(AdapterRecords.answer(WHOLE), "/bin/acme"))
                .isEqualTo(WHOLE);
        assertThat(AdapterDescription.parse(WHOLE.asMap(), "/bin/acme")).isEqualTo(WHOLE);
    }

    @Test
    void theModeAndTheCallGiveTheSameDocument() {
        assertThat(WHOLE.asMap()).isEqualTo(AdapterRecords.answer(WHOLE).toDocument());
        assertThat(DescribeAnswer.read(WHOLE.asMap()).orThrow())
                .isEqualTo(AdapterRecords.answer(WHOLE));
    }

    @Test
    void aDescribeOfNothingButServicesCarriesNoOtherMember() {
        final AdapterDescription plain =
                new AdapterDescription("acme", WHOLE.services(), List.of());

        assertThat(plain.asMap()).containsOnlyKeys("adapter", "services");
    }

    @Test
    void aMemberOfAWrongTypeIsRefusedByItsNameAndNeverByItsValue() {
        final Map<String, List<Object>> wrong = new LinkedHashMap<>();
        wrong.put("services", List.of("S3CR3T", List.of("S3CR3T"), Map.of("a", "S3CR3T")));
        wrong.put("git", List.of(Map.of("addresses", "S3CR3T"), Map.of("addresses", List.of(1))));
        wrong.put("ciPaths", List.of("S3CR3T", List.of(Map.of("a", "S3CR3T"))));
        wrong.put("apiAliases", List.of("S3CR3T", List.of("S3CR3T")));
        wrong.put(
                "revocationHints",
                List.of("S3CR3T", Map.of("byClientPrefix", "S3CR3T"), Map.of("default", 1)));
        wrong.put("keySettingsPage", List.of(List.of("S3CR3T")));
        for (final String text :
                List.of(
                        "accountKeysPage",
                        "deployKeysPage",
                        "pullRequestRef",
                        "gitUserName",
                        "displayName")) {
            wrong.put(text, List.of(List.of("S3CR3T")));
        }
        wrong.put("knownHosts", List.of("S3CR3T", List.of("S3CR3T")));

        wrong.forEach(
                (member, values) ->
                        values.forEach(
                                value -> {
                                    final Map<String, Object> document = WHOLE.asMap();
                                    document.put(member, value);
                                    assertThatThrownBy(
                                                    () ->
                                                            AdapterDescription.parse(
                                                                    document, "/bin/acme"))
                                            .as("%s", member)
                                            .isInstanceOfSatisfying(
                                                    AdapterRefused.class,
                                                    refused -> {
                                                        assertThat(refused.reason())
                                                                .isEqualTo(
                                                                        Reason.DESCRIBE_MALFORMED);
                                                        assertThat(refused.getMessage())
                                                                .contains("acme")
                                                                .contains(
                                                                        member.equals("services")
                                                                                ? "service"
                                                                                : member)
                                                                .doesNotContain("S3CR3T");
                                                    });
                                }));
    }

    /** The places of the members a record leaves unset, at every depth. */
    private static List<String> unset(final Object value, final String place) {
        final List<String> unset = new ArrayList<>();
        if (value instanceof List<?> list) {
            assertThat(list).as(place).isNotEmpty();
            list.forEach(each -> unset.addAll(unset(each, place + "[]")));
        } else if (value instanceof Record record) {
            for (final RecordComponent component : record.getClass().getRecordComponents()) {
                final String name = place + "." + component.getName();
                try {
                    final Object member = component.getAccessor().invoke(record);
                    if (member == null) {
                        unset.add(name);
                    } else {
                        unset.addAll(unset(member, name));
                    }
                } catch (ReflectiveOperationException ex) {
                    throw new AssertionError(name, ex);
                }
            }
        }
        return unset;
    }
}
