package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link Mirrors}. Harm guarded: a check that runs on a wrong or empty list, or on a
 * mirror address written into code, and so reports on something other than the shared lists.
 */
class MirrorsTest {

    @TempDir Path dir;

    private Path list(final String name, final String text) throws IOException {
        return Files.writeString(dir.resolve(name), text);
    }

    @Test
    void readsTheListInPriorityOrderNotFileOrder() throws IOException {
        final Path file =
                list(
                        "ubuntu.list",
                        "http://c.test/u/\tpriority:3\nhttp://a.test/u/\tpriority:1\n"
                                + "http://b.test/u/\tpriority:2\n");

        assertThat(Mirrors.list(file))
                .containsExactly("http://a.test/u/", "http://b.test/u/", "http://c.test/u/");
    }

    @Test
    void refusesAMissingListNamingTheFile() {
        assertThatThrownBy(() -> Mirrors.list(dir.resolve("debian.list")))
                .hasMessageContaining("debian.list");
    }

    @Test
    void refusesAnEmptyListNamingTheFile() throws IOException {
        assertThatThrownBy(() -> Mirrors.list(list("ubuntu.list", "\n\n")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ubuntu.list");
    }

    @Test
    void refusesALineWithoutAnHttpAddressNamingTheFile() throws IOException {
        assertThatThrownBy(
                        () ->
                                Mirrors.list(
                                        list(
                                                "debian.list",
                                                "http://a.test/d/\tpriority:1\nftp://b.test/d/\tpriority:2\n")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("debian.list");
    }

    @Test
    void refusesAnAddressThatCouldBecomeShellOrSedSyntax() throws IOException {
        assertThatThrownBy(
                        () ->
                                Mirrors.list(
                                        list("ubuntu.list", "http://a.test/u/;rm\tpriority:1\n")))
                .hasMessageContaining("ubuntu.list");
    }

    @Test
    void readsTheThreeListsOfARoot() throws IOException {
        ChannelLineTest.writeLists(dir);

        final Mirrors mirrors = Mirrors.read(dir, "amd64");

        assertThat(mirrors.ubuntu()).containsExactly("http://u.test/ubuntu/");
        assertThat(mirrors.debian()).containsExactly("http://d.test/debian/");
        assertThat(mirrors.debianSecurity()).containsExactly("http://d.test/debian-security/");
    }

    @Test
    void arm64TakesUbuntusOwnArchiveForItAndDebiansCommonOne() throws IOException {
        // The x86-64 archives hold no arm64 index, so every install there would fail on them.
        ChannelLineTest.writeLists(dir);

        final Mirrors mirrors = Mirrors.read(dir, "aarch64");

        assertThat(mirrors.ubuntu()).containsExactly("http://p.test/ubuntu-ports/");
        assertThat(mirrors.debian()).containsExactly("http://d.test/debian/");
        assertThat(mirrors.debianSecurity()).containsExactly("http://d.test/debian-security/");
    }

    @Test
    void refusesAnArchitectureNoListServes() throws IOException {
        ChannelLineTest.writeLists(dir);

        assertThatThrownBy(() -> Mirrors.read(dir, "riscv64"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("riscv64");
    }

    @Test
    void aRootWithoutTheListsFailsNamingTheFirstMissing() {
        assertThatThrownBy(() -> Mirrors.read(dir, "amd64")).hasMessageContaining("ubuntu.list");
    }

    @Test
    void theSecurityMirrorFollowsThePositionAndThenTheLastEntry() {
        final Mirrors mirrors = Lists.SAMPLE;

        assertThat(List.of(mirrors.security(0), mirrors.security(1), mirrors.security(5)))
                .containsExactly(
                        "http://first.test/debian-security/",
                        "http://second.test/debian-security/",
                        "http://second.test/debian-security/");
    }

    @Test
    void theSharedListsOfThisRepositoryAreReadable() {
        final Path root = Path.of("").toAbsolutePath().getParent().getParent();

        for (final String architecture : List.of("amd64", "aarch64")) {
            assertThat(Mirrors.read(root, architecture).ubuntu())
                    .as(architecture)
                    .isNotEmpty()
                    .allMatch(a -> a.startsWith("http"));
        }
    }

    @Test
    void noMirrorAddressIsWrittenInTheChecksCode() throws IOException {
        final Path main = Path.of("src/main/java");
        final java.util.regex.Pattern address =
                java.util.regex.Pattern.compile(
                        "https?://[^\"\\s]*(ubuntu|debian|fedora|kernel\\.org|cloudfront|fau\\.de)");
        try (var files = Files.walk(main)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(address.matcher(Files.readString(file)).find())
                        .as("a mirror address in " + file)
                        .isFalse();
            }
        }
    }
}
