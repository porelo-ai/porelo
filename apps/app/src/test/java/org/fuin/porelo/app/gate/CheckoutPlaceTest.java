package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The place an approval writes to, with a real repository. */
class CheckoutPlaceTest {

    @TempDir Path dir;

    // Harm: git reads the percent signs of a file address and moves the branch the person stands
    // on.
    @Test
    void aBranchCheckedOutBehindAFileAddressWithPercentSignsIsRefused() {
        final Path checkout = dir.resolve("a folder+more");
        git(dir, "init", "-q", "-b", "main", checkout.toString());
        final String plain = checkout.toUri().toString().replace("file:///", "/");
        for (final String address :
                List.of(
                        checkout.toString(),
                        "file://" + checkout,
                        "file://" + (plain.endsWith("/") ? plain : plain + "/"))) {
            final GitGate gate =
                    new GitGate(
                            new ProcessCommandRunner(),
                            dir.resolve("mirror.git"),
                            GateMode.GATEKEEPING,
                            address);

            assertThatThrownBy(
                            () ->
                                    CheckoutPlace.refuse(
                                            context(), gate, "t", "main", "a".repeat(40)))
                    .as(address)
                    .isInstanceOf(GateException.BranchCheckedOut.class);
        }
    }

    private PoreloContext context() {
        return new PoreloContext(
                new ProcessCommandRunner(),
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("c"),
                                dir.resolve("d"),
                                dir.resolve("s"),
                                dir.resolve("r"),
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }

    private static void git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(all));
    }
}
