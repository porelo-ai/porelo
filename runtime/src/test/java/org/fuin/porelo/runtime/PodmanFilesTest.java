package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.ExecWay;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskFilesContract;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;

/**
 * Runs the {@link TaskFiles} contract against podman, over a stand-in for podman that answers the
 * read's fixed script by its exit codes, as {@code PinnedBinaryInContainerTest} and the pin of the
 * script itself in {@code PodmanTest} keep it.
 */
class PodmanFilesTest extends TaskFilesContract {

    /** The id Porelo recorded for the task. */
    private static final String ID = "a1b2c3";

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    private @Nullable StandInPodman standIn;

    /** The way of the task's container. */
    protected ExecWay way() {
        return ExecWay.NAMES_USERS;
    }

    /** The program podman recorded for the task's container. */
    protected String runtime() {
        return "crun";
    }

    @Override
    protected TaskFiles given(final Map<String, There> paths) {
        final List<String> read = new ArrayList<>();
        // 'sh -c SCRIPT sh PATH FOLDER NAME' is a copy out, which really runs, over the files here.
        read.add("if [ $# -eq 7 ]; then");
        read.add("  f=" + StandInPodman.quoted(directory.resolve("stand-in-files").toString()));
        read.add("  exec sh -c \"$3\" sh \"$f$5\" \"$f$6\" \"$7\"");
        read.add("fi");
        read.add("p=$5; n=$6");
        read.add("case \"$p\" in");
        paths.forEach(
                (path, there) ->
                        read.add(
                                StandInPodman.quoted(path)
                                        + ") "
                                        + switch (there) {
                                            case Regular regular ->
                                                    "printf '%s' "
                                                            + StandInPodman.quoted(
                                                                    regular.content())
                                                            + " | head -c \"$n\"; exit 0;;";
                                            case Linked _ -> "exit 4;;";
                                            case NotAFile _ -> "exit 5;;";
                                        }));
        read.add("*) exit 3;;");
        read.add("esac");
        // 'sh -c SCRIPT sh PATH MOST': the path is the fifth word of the command.
        standIn =
                new StandInPodman(
                        directory, ID, runtime(), List.of("sh) " + String.join("\n", read) + ";;"));
        try {
            for (final Map.Entry<String, There> entry : paths.entrySet()) {
                final Path file = standIn.files().resolve(entry.getKey().substring(1));
                if (entry.getValue() instanceof Regular regular) {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, regular.content());
                } else if (entry.getValue() instanceof NotAFile) {
                    Files.createDirectories(file);
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        standIn.named();
        return new Podman(runner, standIn.executable())
                .recognizing(Map.of(TASK, ID)::get)
                .running(new ExecWays(runtime -> way()))
                .files();
    }

    /** Looks at one command as podman was given it. */
    protected void found(final List<String> arguments) {
        assertThat(arguments).isNotEmpty();
    }

    @AfterEach
    void clearTheStandIn() {
        if (standIn != null) {
            standIn.calls().forEach(call -> found(call.arguments()));
        }
        StandInPodman.cleared();
    }

    @Override
    protected @Nullable Written written(final String path) {
        final List<StandInPodman.Call> calls = standIn == null ? List.of() : standIn.calls();
        int made = -1;
        int tee = -1;
        String mode = null;
        String content = null;
        String owner = null;
        for (int n = 0; n < calls.size(); n++) {
            final List<String> arguments = StandInPodman.named(calls.get(n).arguments(), ID);
            final List<String> command =
                    arguments.subList(arguments.indexOf(ID) + 1, arguments.size());
            if (command.equals(List.of("mkdir", "-p", path.substring(0, path.lastIndexOf('/'))))) {
                made = n;
            } else if (command.equals(List.of("tee", path))) {
                tee = n;
                content = calls.get(n).input();
                owner = arguments.get(2);
            } else if (command.size() == 3
                    && command.get(0).equals("chmod")
                    && command.get(2).equals(path)
                    && n > tee
                    && tee >= 0) {
                mode = command.get(1);
            }
        }
        if (made < 0 || tee < made || content == null || mode == null || owner == null) {
            return null;
        }
        return new Written(content, mode, owner);
    }

    @Override
    protected boolean reached() {
        return standIn != null && !standIn.calls().isEmpty();
    }
}
