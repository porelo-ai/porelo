package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm: scenarios that run on no machine, or a build's binary missing from the machine that tests.
 */
class LegShareTest {

    @Test
    void everyPartOfTheFeaturesAndTheRestartsHaveAMachineEach() {
        final List<List<String>> passes = Leg.suitePasses(List.of("build"));
        for (int machines = 1; machines <= 9; machines++) {
            final int of = machines;
            final List<String> parts = new ArrayList<>();
            int restarts = 0;
            for (final Leg.Share share : Leg.Share.of(machines)) {
                final List<String> pass = share.pass(passes);
                pass.stream()
                        .filter(each -> each.startsWith("-Dporelo.acceptance.part="))
                        .forEach(parts::add);
                if (pass.containsAll(passes.getLast())) {
                    restarts++;
                } else {
                    assertThat(pass).as("a feature part").containsAll(passes.getFirst());
                }
            }
            assertThat(parts)
                    .as("the parts of %s machines", machines)
                    .containsExactlyInAnyOrderElementsOf(
                            java.util.stream.IntStream.rangeClosed(1, machines)
                                    .mapToObj(part -> "-Dporelo.acceptance.part=" + part + "/" + of)
                                    .toList());
            assertThat(restarts).as("the restarts beside %s machines", machines).isEqualTo(1);
        }
    }

    @Test
    void aMissingBinaryStopsTheMachineAndAllOfThemRun(@TempDir final Path tree) throws Exception {
        final Path ci = Files.createDirectories(tree.resolve("ci"));
        Files.writeString(ci.resolve("leg-binaries"), "a/porelo\nc/bill.cdx.json\n");
        Files.writeString(ci.resolve("leg-test-binaries"), "b/stub\n");
        for (final String each : List.of("a/porelo", "c/bill.cdx.json", "b/stub")) {
            Files.createDirectories(tree.resolve(each).getParent());
            Files.writeString(tree.resolve(each), "built");
        }

        assertThat(checked(tree)).isZero();
        assertThat(Files.isExecutable(tree.resolve("a/porelo"))).isTrue();
        assertThat(Files.isExecutable(tree.resolve("b/stub"))).isTrue();
        assertThat(Files.isExecutable(tree.resolve("c/bill.cdx.json"))).isFalse();

        Files.delete(tree.resolve("b/stub"));
        assertThat(checked(tree)).as("without the stub").isNotZero();
    }

    /** The machine's own command, its unpacking left out: the files lie there already. */
    private static int checked(final Path tree) throws IOException, InterruptedException {
        final String command = Leg.unpackBuilt();
        final String check = command.substring(command.indexOf("cat ci/"));
        return new ProcessBuilder("sh", "-c", check)
                .directory(tree.toFile())
                .inheritIO()
                .start()
                .waitFor();
    }
}
