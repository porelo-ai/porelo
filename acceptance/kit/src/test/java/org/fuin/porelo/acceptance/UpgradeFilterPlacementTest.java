package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the filter placement of {@code task-upgrade.py}: the script is loaded as a module in a
 * Python whose home is a temporary directory, so that nothing outside it is touched.
 */
class UpgradeFilterPlacementTest {

    @TempDir Path home;

    private record Ran(int status, String text) {}

    private Path adapters() {
        return home.resolve(".local/share/porelo/adapters");
    }

    private Path filter(String body) throws IOException {
        final Path file = Files.writeString(home.resolve("pinned-filter"), body);
        return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }

    private Ran place(Path source) throws Exception {
        final Path script = home.resolve("task_upgrade.py");
        try (InputStream in = UpgradeSteps.class.getResourceAsStream("task-upgrade.py")) {
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
        }
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "python3",
                                "-I",
                                "-c",
                                "import importlib.util, sys\n"
                                        + "spec = importlib.util.spec_from_file_location('task_upgrade', sys.argv[1])\n"
                                        + "module = importlib.util.module_from_spec(spec)\n"
                                        + "spec.loader.exec_module(module)\n"
                                        + "from pathlib import Path\n"
                                        + "print(module.place_filter(Path(sys.argv[2])))\n",
                                script.toString(),
                                source.toString())
                        .redirectErrorStream(true);
        builder.environment().put("HOME", home.toString());
        final Process process = builder.start();
        final String text;
        try (var output = process.getInputStream()) {
            text = new String(output.readAllBytes(), StandardCharsets.UTF_8);
        }
        return new Ran(process.waitFor(), text);
    }

    private List<Path> installed() throws IOException {
        if (!Files.exists(adapters())) {
            return List.of();
        }
        try (Stream<Path> all = Files.walk(adapters())) {
            return all.filter(Files::isRegularFile).toList();
        }
    }

    @Test
    void theFilterIsPlacedUnderTheNameItsDescribeGives() throws Exception {
        final Ran ran =
                place(
                        filter(
                                "#!/bin/sh\n[ \"$1\" = describe ] && printf '%s\\n'"
                                        + " '{\"adapter\":\"relay\",\"services\":[]}'\nexit 0\n"));

        assertThat(ran.status()).as("the placement: %s", ran.text()).isZero();
        assertThat(adapters().resolve("relay/adapter"))
                .as("Porelo refuses an adapter whose directory differs from its describe's name")
                .isRegularFile()
                .isExecutable();
        assertThat(adapters().resolve("message-filter")).as("no other name").doesNotExist();
    }

    @Test
    void aFilterWhoseDescribeFailsOrNamesNoValidAdapterIsRefusedAndNothingIsPlaced()
            throws Exception {
        for (final String body :
                List.of(
                        "#!/bin/sh\nexit 3\n",
                        "#!/bin/sh\n[ \"$1\" = describe ] && printf '%s\\n' '{\"services\":[]}'\n",
                        "#!/bin/sh\n[ \"$1\" = describe ] && printf '%s\\n' '{\"adapter\":\"Bad Name\"}'\n",
                        "#!/bin/sh\n[ \"$1\" = describe ] && printf '%s\\n' 'not json'\n")) {
            final Ran ran = place(filter(body));

            assertThat(ran.status()).as("a refused filter fails loudly: %s", body).isNotZero();
            assertThat(ran.text()).as("the failure says why").contains("describe");
            assertThat(installed()).as("nothing placed").isEmpty();
        }
    }

    @Test
    void anOlderMessageFilterDirectoryIsLeftAsItIs() throws Exception {
        final Path older = adapters().resolve("message-filter/adapter");
        Files.createDirectories(older.getParent());
        Files.writeString(older, "an older filter");

        final Ran ran =
                place(
                        filter(
                                "#!/bin/sh\n[ \"$1\" = describe ] && printf '%s\\n'"
                                        + " '{\"adapter\":\"relay\"}'\nexit 0\n"));

        assertThat(ran.status()).as("the placement: %s", ran.text()).isZero();
        assertThat(Files.readString(older))
                .as("not removed, not touched")
                .isEqualTo("an older filter");
    }
}
