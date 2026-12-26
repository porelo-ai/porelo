package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards what the host's own program names of Porelo: the wire's package, which host-files shares,
 * the process identities and the feature locks of {@code core-process}, and the installed forge
 * adapter client. Which jar of the shared package it may use, porelo-wire, porelo-wire-adapter and
 * porelo-host-files but not porelo-task-records, ModuleRelationsTest holds. Harm: root's program
 * reaching into the applications or their environment-derived paths, or into the organization's
 * adapter beyond the forge's administration, so that what runs as root grows with every area.
 */
class HostBoundaryTest {

    /**
     * A Porelo class a source names, imported or written out, or a whole package imported: its
     * package and its name, or {@code *}.
     */
    private static final Pattern NAMED =
            Pattern.compile(
                    "org\\.fuin\\.porelo\\.((?:[a-z][a-z0-9]*\\.)*[a-z][a-z0-9]*)\\.([A-Z]\\w*|\\*)");

    /** The packages whose every class the host may name. */
    private static final Set<String> PACKAGES =
            Set.of("wire", "host", "core.process", "core.feature");

    /** The single classes the host may name in packages it may not otherwise. */
    private static final Set<String> CLASSES =
            Set.of(
                    "build.api.InstalledAdminWriter",
                    "build.api.ForgeAccess",
                    "build.api.DeployKey",
                    "build.api.DeployKeyAdded",
                    "build.api.ForgeAdminRefused",
                    "build.api.BuildReaderException",
                    // A number the machine's processor decides, for opening its own locks.
                    "core.hardening.NoFollowFlag",
                    "core.project.AddressInstance",
                    "contracts.base.Json",
                    "contracts.base.JsonException");

    /** What a source names that the host may not. */
    static List<String> beyond(final String source) {
        final List<String> found = new ArrayList<>();
        final Matcher matcher = NAMED.matcher(source);
        while (matcher.find()) {
            final String pkg = matcher.group(1);
            final boolean allowed =
                    PACKAGES.contains(pkg)
                            || pkg.startsWith("wire.")
                            || CLASSES.contains(pkg + "." + matcher.group(2));
            if (!allowed) {
                found.add(pkg + "." + matcher.group(2));
            }
        }
        return found;
    }

    @Test
    void the_host_names_only_the_wire_core_processes_and_the_forge_adapter_client()
            throws IOException {
        final Path main = Path.of("src/main/java").toAbsolutePath();
        final Set<String> beyond = new TreeSet<>();
        final List<Path> sources;
        try (Stream<Path> files = Files.walk(main)) {
            sources = files.filter(path -> path.toString().endsWith(".java")).toList();
        }
        assertThat(sources).as("the host's sources are found").hasSizeGreaterThan(20);
        for (final Path source : sources) {
            for (final String named : beyond(Files.readString(source))) {
                beyond.add(main.relativize(source) + " names " + named);
            }
        }

        assertThat(beyond).isEmpty();
    }

    @Test
    void the_check_finds_a_class_of_another_package() {
        assertThat(beyond("import org.fuin.porelo.contracts.base.Json;")).isEmpty();
        assertThat(beyond("import org.fuin.porelo.core.process.LinuxProcesses;")).isEmpty();
        assertThat(beyond("import org.fuin.porelo.core.feature.FeatureLocks;")).isEmpty();
        assertThat(beyond("x = new org.fuin.porelo.build.api.InstalledAdminWriter(e, n, s);"))
                .isEmpty();
        assertThat(beyond("import org.fuin.porelo.core.project.Project;"))
                .containsExactly("core.project.Project");
        assertThat(beyond("import org.fuin.porelo.organization.gittree.GitTreeStore;"))
                .containsExactly("organization.gittree.GitTreeStore");
        assertThat(beyond("import org.fuin.porelo.vault.*;")).containsExactly("vault.*");
        assertThat(beyond("import org.fuin.porelo.organization.gittree.*;"))
                .containsExactly("organization.gittree.*");
        assertThat(beyond("import org.fuin.porelo.wire.*;")).isEmpty();
        assertThat(beyond("x = org.fuin.porelo.vault.RegistryText.printable(y);"))
                .containsExactly("vault.RegistryText");
    }
}
