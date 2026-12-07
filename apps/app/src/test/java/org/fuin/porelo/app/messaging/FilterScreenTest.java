package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a file given to a task starting unscreened because the filter's answer was short,
 * doubled, about another file or contradicted its exit code.
 */
class FilterScreenTest {

    private static final List<String> NAMES = List.of("a.txt", "b.txt");

    @TempDir Path dir;

    @Test
    void everyFileAcceptedIsNoRejection() {
        assertThat(FilterScreen.decided(NAMES, 0, "a.txt\tACCEPTED\nb.txt\tACCEPTED\n").accepted())
                .isTrue();
    }

    @Test
    void aRejectionIsNamedByItsPositionAlsoWhenTheFilterShowsAHash() {
        assertThat(
                        FilterScreen.decided(
                                        NAMES,
                                        1,
                                        "a.txt\tACCEPTED\n  finding: ignored\nsha256-0123456789ab\tREJECTED\t2\n")
                                .rejected())
                .containsExactly("b.txt");
    }

    @Test
    void anyAnswerThatCannotBeTrustedFailsClosed() {
        for (final Object[] bad :
                new Object[][] {
                    {2, "a.txt\tACCEPTED\nb.txt\tACCEPTED\n"},
                    {0, "a.txt\tACCEPTED\n"},
                    {0, "a.txt\tACCEPTED\nb.txt\tACCEPTED\nb.txt\tACCEPTED\n"},
                    {0, "a.txt\tACCEPTED\nc.txt\tACCEPTED\n"},
                    {0, "a.txt\tACCEPTED\nsha256-0123456789ab\tACCEPTED\n"},
                    {0, "a.txt\tACCEPTED\nb.txt\tREJECTED\t1\n"},
                    {1, "a.txt\tACCEPTED\nb.txt\tACCEPTED\n"},
                    {1, "a.txt\tACCEPTED\nb.txt\tREJECTED\t0\n"},
                    {1, "a.txt\tACCEPTED\nb.txt\tREJECTED\n"},
                    {1, "a.txt ACCEPTED\nb.txt REJECTED 1\n"},
                    {1, ""}
                }) {
            assertThatThrownBy(() -> FilterScreen.decided(NAMES, (Integer) bad[0], (String) bad[1]))
                    .as("%s", java.util.Arrays.toString(bad))
                    .isInstanceOf(FilterScreen.Failed.class);
        }
    }

    @Test
    void stagesEachFileInAFreshPrivateDirectoryAndPassesOneScreenArgumentPerFile()
            throws IOException {
        final List<String> seen = new ArrayList<>();
        final FakeCommandRunner runner =
                new FakeCommandRunner() {
                    @Override
                    public org.fuin.porelo.core.process.CommandResult run(
                            final org.fuin.porelo.core.process.Command command) {
                        try {
                            for (final String each : command.arguments()) {
                                if (each.contains("/screen-")) {
                                    seen.add(
                                            Files.readString(Path.of(each))
                                                    + Files.getPosixFilePermissions(
                                                            Path.of(each).getParent()));
                                }
                            }
                        } catch (final IOException ex) {
                            throw new IllegalStateException(ex);
                        }
                        return super.run(command);
                    }
                };
        runner.answering("--screen", "a.txt\tACCEPTED\nb.txt\tACCEPTED\n");
        final Map<String, String> files = new LinkedHashMap<>();
        files.put("a.txt", "one");
        files.put("b.txt", "two");

        final FilterScreen.Result result =
                FilterScreen.screen(runner, Path.of("/x/filter"), LimitFactors.DEFAULT, files, dir);

        assertThat(result.accepted()).isTrue();
        assertThat(seen).hasSize(2);
        assertThat(seen.get(0)).startsWith("one").contains("OWNER_READ");
        assertThat(seen.get(0)).doesNotContain("GROUP").doesNotContain("OTHERS");
        try (var left = Files.list(dir)) {
            assertThat(left).as("the staging directory is removed").isEmpty();
        }
    }

    @Test
    void refusesAGivenNameThatIsNoPlainFileNameAndMoreThanSixteenFiles() {
        final FakeCommandRunner runner = new FakeCommandRunner();
        assertThatThrownBy(
                        () ->
                                FilterScreen.screen(
                                        runner,
                                        Path.of("/x/filter"),
                                        LimitFactors.DEFAULT,
                                        Map.of("../up", "x"),
                                        dir))
                .isInstanceOf(FilterScreen.Failed.class);
        final Map<String, String> many = new LinkedHashMap<>();
        for (int at = 0; at <= FilterScreen.MOST_FILES; at++) {
            many.put("f" + at, "x");
        }
        assertThatThrownBy(
                        () ->
                                FilterScreen.screen(
                                        runner,
                                        Path.of("/x/filter"),
                                        LimitFactors.DEFAULT,
                                        many,
                                        dir))
                .isInstanceOf(FilterScreen.Failed.class);
        assertThat(runner.invocations()).isEmpty();
    }
}
