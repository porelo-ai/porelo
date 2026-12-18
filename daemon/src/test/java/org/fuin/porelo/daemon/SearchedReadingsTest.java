package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.wire.varlink.VarlinkConnection;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;

/** A list is searched and paged from what was read once, each row once and in order. */
class SearchedReadingsTest {

    private static final String GONE = PoreloDaemon.INTERFACE + ".ForgeReadingGone";

    private final AtomicReference<Instant> now =
            new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));

    private final SearchedReadings readings = new SearchedReadings(now::get, "rows", "name");

    private static SearchedReadings.Reading of(final String what, final String... names) {
        return new SearchedReadings.Reading(
                what,
                Arrays.stream(names).map(SearchedReadingsTest::row).toList(),
                Map.of("beside", "b"));
    }

    private static Map<String, Object> row(final String name) {
        return Map.of("name", name);
    }

    /** More than two messages hold, half of them odd, each half more than one message holds. */
    private static SearchedReadings.Reading large() {
        final String filler = "x".repeat(10_000);
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            rows.add(Map.of("name", (i % 2 == 0 ? "Even-" : "Odd-") + i, "filler", filler));
        }
        return new SearchedReadings.Reading("", rows, Map.of("beside", "b"));
    }

    private static List<?> rows(final Map<String, Object> reply) {
        return (List<?>) reply.get("rows");
    }

    private static Map<?, ?> paged(final Map<String, Object> reply) {
        assertThat(reply).as("a reply that does not hold every row").containsKey("paged");
        return (Map<?, ?>) reply.get("paged");
    }

    private static void gone(final String name, final Runnable call) {
        final VarlinkException refused = catchThrowableOfType(VarlinkException.class, call::run);
        assertThat(refused).as("'%s' is refused", name).isNotNull();
        assertThat(refused.getErrorName()).as("the error for '%s'", name).isEqualTo(GONE);
        assertThat(refused.getParameters()).as("what it names").isEqualTo(Map.of("reading", name));
    }

    private List<Object> everyPage(final Map<String, Object> first) {
        final List<Object> all = new ArrayList<>(rows(first));
        final String reading = (String) paged(first).get("reading");
        Object next = paged(first).get("next");
        while (next != null) {
            assertThat(next).as("where the next page starts").isEqualTo(all.size());
            final Map<String, Object> page = readings.page(reading, ((Number) next).longValue());
            assertThat(ReviewCut.bytes(page))
                    .as("the page's bytes")
                    .isLessThanOrEqualTo(VarlinkConnection.MAX_MESSAGE);
            all.addAll(rows(page));
            next = page.get("next");
        }
        return all;
    }

    @Test
    void whatFitsOneMessageIsWholeAndNamesItsReading() {
        final Map<String, Object> reply = readings.first(of("", "a", "b"), null);

        assertThat(reply).as("the reply").containsOnlyKeys("rows", "beside", "reading");
        assertThat(rows(reply)).as("its rows").isEqualTo(List.of(row("a"), row("b")));
    }

    // Harm: a search looks only in what the search before it left.
    @Test
    void aKeptReadingIsSearchedAgainInAllItsRowsCaseIgnored() {
        final String reading =
                (String) readings.first(of("", "Shop", "shed", "barn"), "shop").get("reading");

        final Map<String, Object> reply = readings.again(reading, "", "SH");

        assertThat(rows(reply)).as("what it found").isEqualTo(List.of(row("Shop"), row("shed")));
        assertThat(reply)
                .as("the same reading, and what is beside it")
                .containsEntry("reading", reading)
                .containsEntry("beside", "b");
    }

    // Harm: a row is lost or shown twice where one message ends and the next begins.
    @Test
    void thePagesHoldEveryRowOnceInOrder() {
        final SearchedReadings.Reading large = large();
        final Map<String, Object> whole = readings.first(large, null);

        assertThat(paged(whole).get("total")).as("rows in all").isEqualTo(1000);
        assertThat(paged(whole).get("reading"))
                .as("the rows paged have a name of their own")
                .isNotEqualTo(whole.get("reading"));
        assertThat(everyPage(whole)).as("every page's rows").isEqualTo(large.rows());

        final Map<String, Object> odd = readings.again((String) whole.get("reading"), "", "odd");
        assertThat(paged(odd).get("total")).as("rows found").isEqualTo(500);
        assertThat(everyPage(odd))
                .as("every page of what was found")
                .isEqualTo(
                        large.rows().stream()
                                .filter(each -> String.valueOf(each.get("name")).startsWith("Odd"))
                                .toList());
    }

    // Harm: a person's typing drives out the reading it searches, and every forge is asked again.
    @Test
    void searchesNeverTakeTheWholeReadingsPlace() {
        final Map<String, Object> whole = readings.first(large(), null);
        final String reading = (String) whole.get("reading");
        final String first = (String) paged(readings.again(reading, "", "even")).get("reading");
        String newest = first;
        for (int i = 0; i < SearchedReadings.MOST_READINGS; i++) {
            newest = (String) paged(readings.again(reading, "", "odd")).get("reading");
        }

        gone(first, () -> readings.page(first, 0));
        assertThat(rows(readings.page(newest, 0))).as("the newest search's rows").isNotEmpty();
        assertThat(rows(readings.page((String) paged(whole).get("reading"), 0)))
                .as("the whole reading's own pages")
                .isNotEmpty();
    }

    @Test
    void theReadingLeastUsedMakesRoomAndAUseKeepsOne() {
        final String used = (String) readings.first(of("", "a"), null).get("reading");
        final String unused = (String) readings.first(of("", "a"), null).get("reading");
        for (int i = 2; i < SearchedReadings.MOST_READINGS; i++) {
            readings.first(of("", "a"), null);
        }
        readings.again(used, "", null);

        readings.first(of("", "a"), null);

        assertThat(rows(readings.again(used, "", null))).as("the one used").hasSize(1);
        gone(unused, () -> readings.again(unused, "", null));
    }

    @Test
    void aReadingIsKeptTenMinutesAfterItsLastUse() {
        final String reading = (String) readings.first(of("", "a"), null).get("reading");
        now.set(now.get().plus(SearchedReadings.KEPT).minusMillis(1));
        readings.again(reading, "", null);
        now.set(now.get().plus(SearchedReadings.KEPT).minusMillis(1));
        assertThat(rows(readings.again(reading, "", null))).as("used in between").hasSize(1);

        now.set(now.get().plus(SearchedReadings.KEPT));

        gone(reading, () -> readings.again(reading, "", null));
    }

    // Harm: one repository's branches are shown as another's.
    @Test
    void aReadingOfAnotherThingOrAnotherKindIsGone() {
        final String reading = (String) readings.first(of("one", "a"), null).get("reading");
        final SearchedReadings other = new SearchedReadings(now::get, "rows", "name");

        gone(reading, () -> readings.again(reading, "two", null));
        gone(reading, () -> other.again(reading, "one", null));
        gone(reading, () -> readings.page(reading, 0));
        gone(reading + "-all", () -> other.page(reading + "-all", 0));
        gone("", () -> readings.page("", 0));
    }

    @Test
    void aPositionOutsideTheRowsIsRefusedByName() {
        final String paged = (String) paged(readings.first(large(), null)).get("reading");
        for (final long from : new long[] {-1, 1000, Long.MAX_VALUE}) {
            final VarlinkException refused =
                    catchThrowableOfType(VarlinkException.class, () -> readings.page(paged, from));
            assertThat(refused).as("position %d", from).isNotNull();
            assertThat(refused.getErrorName()).isEqualTo("org.varlink.service.InvalidParameter");
            assertThat(refused.getParameters()).isEqualTo(Map.of("parameter", "from"));
        }
    }
}
