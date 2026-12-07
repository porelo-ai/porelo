package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The trailers a project asks of each commit a task pushes, judged at the gate. */
class RequiredTrailersTest {

    @TempDir Path dir;

    private RequiredTrailers judge(
            final FakeMirror mirror, final Map<String, List<String>> wanted) {
        return new RequiredTrailers(dir.resolve("mirror.git"), wanted, mirror);
    }

    @Test
    void aCommitCarryingAnyOneOfSeveralAcceptedValuesPasses() throws Exception {
        final FakeMirror mirror = FakeMirror.line("c", 3);

        assertThat(
                        judge(mirror, Map.of("Customer", List.of("b", "a")))
                                .judge(SignedArrivals.ZERO, FakeMirror.id("c3")))
                .isNull();
    }

    @Test
    void aCommitWithoutAnyAcceptedValueIsRefusedNamingTheCommitAndTheTrailer() throws Exception {
        final FakeMirror mirror = FakeMirror.line("c", 3);

        assertThat(
                        judge(mirror, Map.of("Customer", List.of("x", "y")))
                                .judge(SignedArrivals.ZERO, FakeMirror.id("c3")))
                .contains(FakeMirror.id("c3"))
                .contains("'Customer' with one of 'x', 'y'");
    }

    @Test
    void everyKeyIsRequiredAndTheFirstMissingOneIsNamed() throws Exception {
        final FakeMirror mirror = FakeMirror.line("c", 2);
        final Map<String, List<String>> wanted = new java.util.LinkedHashMap<>();
        wanted.put("Customer", List.of("a"));
        wanted.put("Region", List.of("eu"));

        assertThat(judge(mirror, wanted).judge(SignedArrivals.ZERO, FakeMirror.id("c2")))
                .contains("'Region: eu'");
    }

    @Test
    void aCommitWithNoTrailersAtAllIsRefused() throws Exception {
        final FakeMirror mirror = FakeMirror.line("c", 2);
        mirror.untrailed.add(FakeMirror.id("c2"));

        assertThat(
                        judge(mirror, Map.of("Customer", List.of("a")))
                                .judge(SignedArrivals.ZERO, FakeMirror.id("c2")))
                .contains(FakeMirror.id("c2"))
                .contains("'Customer: a'");
    }

    @Test
    void aKeyOrValueThatIsNoTrailerIsRefusedWhenTheJudgeIsMade() {
        final FakeMirror mirror = FakeMirror.line("c", 1);

        assertThatThrownBy(() -> judge(mirror, Map.of("bad key", List.of("a"))))
                .hasMessageContaining("no trailer name");
        assertThatThrownBy(() -> judge(mirror, Map.of("Customer", List.of("a\nb"))))
                .hasMessageContaining("printable ASCII");
        assertThatThrownBy(() -> judge(mirror, Map.of("Customer", List.of())))
                .hasMessageContaining("no value");
        assertThatThrownBy(() -> judge(mirror, Map.of())).hasMessageContaining("no trailer");
    }

    @Test
    void theLinesAreWrittenAsACommitCarriesThem() {
        assertThat(judge(FakeMirror.line("c", 1), Map.of("Customer", List.of("a", "b"))).lines())
                .containsEntry("Customer", List.of("Customer: a", "Customer: b"));
    }

    @Test
    void theGateRefusesAValueWithSpaceAtItsEndsOrAC1ControlAsTheStartDoes() {
        final FakeMirror mirror = FakeMirror.line("c", 1);

        for (final String bad : List.of(" a", "a ", "a\u0085b", "a\u009fb", "a`b")) {
            assertThatThrownBy(() -> judge(mirror, Map.of("Customer", List.of(bad))))
                    .as("'%s'", bad)
                    .hasMessageContaining("trailer 'Customer'");
        }
    }
}
