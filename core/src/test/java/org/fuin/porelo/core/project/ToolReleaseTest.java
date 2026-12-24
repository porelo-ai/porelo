package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.ToolRelease.Access;
import org.fuin.porelo.core.project.ToolRelease.Entries;
import org.fuin.porelo.core.project.ToolRelease.Kind;
import org.junit.jupiter.api.Test;

/** What a release allows and contains. Harm: a task calls or hands on what it was not granted. */
class ToolReleaseTest {

    private static ToolRelease tools(final List<String> names, final List<String> patterns) {
        return new ToolRelease(
                new Entries(names, patterns), null, Entries.NONE, Entries.NONE, false);
    }

    private static ToolRelease access(final Access access) {
        return new ToolRelease(Entries.NONE, access, Entries.NONE, Entries.NONE, false);
    }

    @Test
    void aNameIsAllowedWhenListedOrMatchedWhole() {
        final ToolRelease release = tools(List.of("getStory"), List.of("set.*", "a|b"));

        assertThat(release.allows(Kind.TOOL, "getStory", null)).isTrue();
        assertThat(release.allows(Kind.TOOL, "setFields", null)).isTrue();
        assertThat(release.allows(Kind.TOOL, "resetFields", null))
                .as("a pattern is held to the whole name")
                .isFalse();
        assertThat(release.allows(Kind.TOOL, "ab", null))
                .as("an alternative is held to the whole name too")
                .isFalse();
        assertThat(release.allows(Kind.TOOL, "getStory\n", null)).isFalse();
        assertThat(release.allows(Kind.TOOL, null, null)).isFalse();
    }

    @Test
    void eachKindIsJudgedByItsOwnEntriesAlone() {
        final ToolRelease release =
                new ToolRelease(
                        new Entries(List.of("one"), List.of()),
                        Access.WRITE,
                        new Entries(List.of(), List.of("stories/.*")),
                        Entries.NONE,
                        false);

        assertThat(release.allows(Kind.RESOURCE, "stories/1", null)).isTrue();
        assertThat(release.allows(Kind.TOOL, "stories/1", null)).isFalse();
        assertThat(release.allows(Kind.PROMPT, "one", null)).isFalse();
        assertThat(release.allows(Kind.PROMPT, "x", Access.READ))
                .as("an access is for tools alone")
                .isFalse();
        assertThat(release.allows(Kind.RESOURCE, "x", Access.READ)).isFalse();
        assertThat(release.allows(Kind.SAMPLING, null, null)).isFalse();
    }

    @Test
    void anAccessCoversTheClassTheServiceGivesAndNothingWithoutOne() {
        assertThat(access(Access.WRITE).allows(Kind.TOOL, "x", Access.READ)).isTrue();
        assertThat(access(Access.WRITE).allows(Kind.TOOL, "x", Access.WRITE)).isTrue();
        assertThat(access(Access.READ).allows(Kind.TOOL, "x", Access.READ)).isTrue();
        assertThat(access(Access.READ).allows(Kind.TOOL, "x", Access.WRITE)).isFalse();
        assertThat(access(Access.WRITE).allows(Kind.TOOL, "x", null)).isFalse();
    }

    @Test
    void aGrantBeyondItsReleaseIsNamedByItsFirstEntry() {
        final ToolRelease release = tools(List.of("getStory"), List.of("set.*"));

        assertThat(release.beyond(tools(List.of("getStory", "setX"), List.of("set.*")))).isEmpty();
        assertThat(release.beyond(ToolRelease.NOTHING)).isEmpty();
        assertThat(release.beyond(tools(List.of("deleteStory"), List.of())))
                .contains("tools deleteStory");
        assertThat(release.beyond(tools(List.of(), List.of(".*")))).contains("patterns .*");
        assertThat(release.beyond(access(Access.READ))).contains("access read");
        assertThat(access(Access.READ).beyond(access(Access.WRITE))).contains("access write");
        assertThat(access(Access.WRITE).beyond(access(Access.READ))).isEmpty();
        assertThat(access(Access.WRITE).beyond(tools(List.of("getStory"), List.of())))
                .as("the class of a name is unknown, so an access contains none")
                .contains("tools getStory");
        assertThat(
                        release.beyond(
                                new ToolRelease(
                                        Entries.NONE,
                                        null,
                                        Entries.NONE,
                                        new Entries(List.of("getStory"), List.of()),
                                        false)))
                .as("a tool released is no prompt released")
                .contains("prompts.names getStory");
        assertThat(
                        release.beyond(
                                new ToolRelease(
                                        Entries.NONE, null, Entries.NONE, Entries.NONE, true)))
                .contains("sampling true");
    }

    @Test
    void aPatternThatTakesExponentialTimeEndsAsNotGranted() {
        final ToolRelease release = tools(List.of(), List.of("(a+)+b", "(a|b|ab)*c", "(x+x+)+y"));

        assertTimeoutPreemptively(
                Duration.ofSeconds(1),
                () -> {
                    assertThat(release.allows(Kind.TOOL, "a".repeat(2048), null)).isFalse();
                    assertThat(release.allows(Kind.TOOL, "x".repeat(2048), null)).isFalse();
                    assertThat(release.allows(Kind.TOOL, "ab".repeat(1024), null)).isFalse();
                });
    }

    @Test
    void aNameLongerThanTheBoundIsGrantedByNothing() {
        final String longest = "a".repeat(ToolRelease.LONGEST_NAME);

        assertThat(tools(List.of(), List.of("a*")).allows(Kind.TOOL, longest, null)).isTrue();
        assertThat(tools(List.of(), List.of("a*")).allows(Kind.TOOL, longest + "a", null))
                .isFalse();
        assertThat(access(Access.WRITE).allows(Kind.TOOL, longest + "a", Access.READ)).isFalse();
    }

    @Test
    void aRecordReadsBackAsItWasWrittenAndAnotherShapeIsRefused() {
        final ToolRelease release =
                new ToolRelease(
                        new Entries(List.of("a"), List.of("b.*")),
                        Access.READ,
                        new Entries(List.of("stories/1"), List.of()),
                        Entries.NONE,
                        true);

        assertThat(ToolRelease.of(release.document())).isEqualTo(release);
        assertThat(ToolRelease.of(ToolRelease.NOTHING.document())).isEqualTo(ToolRelease.NOTHING);
        assertThat(ToolRelease.NOTHING.document()).as("nothing granted").isEmpty();
        assertThat(release.document())
                .as("the contract's own members")
                .isEqualTo(
                        Map.of(
                                "tools", List.of("a"),
                                "patterns", List.of("b.*"),
                                "access", "read",
                                "resources", Map.of("names", List.of("stories/1")),
                                "sampling", true));
        for (final Map<?, ?> bad :
                List.of(
                        Map.of("sampling", "true"),
                        Map.of("tools", "a"),
                        Map.of("tools", List.of(1)),
                        Map.of("resources", List.of("a")),
                        Map.of("prompts", Map.of("name", List.of("a"))))) {
            assertThatThrownBy(() -> ToolRelease.of(bad))
                    .as("%s", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        final Map<String, Object> more = new java.util.HashMap<>(release.document());
        more.put("acces", "write");
        assertThatThrownBy(() -> ToolRelease.of(more)).isInstanceOf(IllegalArgumentException.class);
        final Map<String, Object> other = new java.util.HashMap<>(release.document());
        other.put("access", "admin");
        assertThatThrownBy(() -> ToolRelease.of(other))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whatIsNoLongerReleasedIsLeftOutOfAGrant() {
        final ToolRelease grant =
                new ToolRelease(
                        new Entries(List.of("a", "b"), List.of("set.*", "get.*")),
                        Access.WRITE,
                        new Entries(List.of("r"), List.of()),
                        new Entries(List.of("p"), List.of()),
                        true);
        final ToolRelease released =
                new ToolRelease(
                        new Entries(List.of("a"), List.of("get.*")),
                        Access.READ,
                        Entries.NONE,
                        new Entries(List.of("p", "q"), List.of()),
                        false);

        final ToolRelease still = grant.within(released);

        assertThat(still)
                .isEqualTo(
                        new ToolRelease(
                                new Entries(List.of("a"), List.of("get.*")),
                                Access.READ,
                                Entries.NONE,
                                new Entries(List.of("p"), List.of()),
                                false));
        assertThat(released.beyond(still)).as("nothing beyond is left").isEmpty();
        assertThat(grant.within(ToolRelease.NOTHING)).isEqualTo(ToolRelease.NOTHING);
        assertThat(grant.within(grant)).isEqualTo(grant);
        assertThat(access(Access.READ).within(access(Access.WRITE))).isEqualTo(access(Access.READ));
        assertThat(ToolRelease.NOTHING.within(grant)).isEqualTo(ToolRelease.NOTHING);
    }

    @Test
    void aPatternThatIsNoExpressionIsRefusedNamingIt() {
        assertThatThrownBy(() -> tools(List.of(), List.of("set(")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'set('");
    }
}
