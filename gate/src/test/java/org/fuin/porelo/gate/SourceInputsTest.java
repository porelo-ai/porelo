package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Holds what git is told about a source to the forms that can only mean what they say. */
class SourceInputsTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                ".",
                "..",
                "../x",
                "a/b",
                "/a",
                "a/",
                "-x",
                "--prefix",
                ".git",
                ".hidden",
                "a\\b",
                " a",
                "a ",
                "a\nb",
                "a\u202eb"
            })
    void aDirectoryThatIsMoreThanOnePlainNameIsRefused(final String directory) {
        assertThatThrownBy(() -> SourceInputs.directory(directory))
                .isInstanceOf(SourceInputs.NotAllowed.class)
                .hasMessageNotContainingAny("\n", "\u202e");
    }

    @Test
    void aDirectoryLongerThanAFileNameIsRefused() {
        assertThat(SourceInputs.directory("a".repeat(255))).hasSize(255);
        assertThatThrownBy(() -> SourceInputs.directory("a".repeat(256)))
                .isInstanceOf(SourceInputs.NotAllowed.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"app", "app-two", "App_3", "app.net", "my docs", "größe"})
    void aPlainNameIsTakenAsGiven(final String directory) {
        assertThat(SourceInputs.directory(directory)).isEqualTo(directory);
    }

    @Test
    void aSubtreeMayLieDeeperWhereEachComponentIsAPlainName() {
        assertThat(SourceInputs.prefix("lib")).isEqualTo("lib");
        assertThat(SourceInputs.prefix("vendor/lib")).isEqualTo("vendor/lib");
        for (final String each :
                List.of(
                        "",
                        "/lib",
                        "lib/",
                        "vendor//lib",
                        "vendor/../lib",
                        "./lib",
                        "vendor/.git",
                        "vendor/-x",
                        "a/".repeat(16) + "a")) {
            assertThatThrownBy(() -> SourceInputs.prefix(each))
                    .as(each)
                    .isInstanceOf(SourceInputs.NotAllowed.class);
        }
    }

    @Test
    void aDirectoryInAnotherOverlapsItAndANameThatOnlyBeginsAlikeDoesNot() {
        assertThat(SourceInputs.overlap("vendor", "vendor/lib")).isTrue();
        assertThat(SourceInputs.overlap("Vendor/lib", "vendor")).isTrue();
        assertThat(SourceInputs.overlap("lib", "LIB")).isTrue();
        assertThat(SourceInputs.overlap("lib", "library")).isFalse();
        assertThat(SourceInputs.overlap("vendor/a", "vendor/b")).isFalse();
    }

    @Test
    void directoriesThatDifferInCaseAloneAreTakenTwice() {
        assertThat(SourceInputs.takenTwice(List.of("app", "docs", "App"))).containsExactly("app");
        assertThat(SourceInputs.takenTwice(List.of("app", "docs"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/acme/app.git",
                "ssh://git@forge.example:7999/acme/app.git",
                "git@forge.example:acme/app.git"
            })
    void anAddressGitReachesWithoutACredentialInItIsTaken(final String address) {
        assertThat(SourceInputs.address(address, false)).isEqualTo(address);
        assertThat(SourceInputs.isLocal(address)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "ext::echo marker",
                "fd::3",
                "http://forge.example/acme/app",
                "git://forge.example/acme/app",
                "file:///srv/app.git",
                "--upload-pack=echo",
                "-oProxyCommand=echo",
                "relative/path",
                "/srv/../etc/app",
                "/srv/a\nb",
                "https://forge.example/a b"
            })
    void anAddressOfAnotherFormIsRefusedEvenWhereAPathIsTaken(final String address) {
        assertThatThrownBy(() -> SourceInputs.address(address, true))
                .isInstanceOf(SourceInputs.NotAllowed.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://bob:marker-secret@forge.example/a/b",
                "https://bob:pa/marker-secret@forge.example/a/b",
                "bob:marker-secret@forge.example",
                "hg::https://bob:marker-secret@forge.example/a/b"
            })
    void anAddressHoldingACredentialIsRefusedWithoutRepeatingIt(final String address) {
        assertThatThrownBy(() -> SourceInputs.address(address, true))
                .isInstanceOf(SourceInputs.NotAllowed.class)
                .hasMessageNotContaining("marker-secret");
    }

    @Test
    void aPathIsTakenOnlyWhereTheMachineIsThePersons() {
        assertThat(SourceInputs.address("/srv/app.git", true)).isEqualTo("/srv/app.git");
        assertThatThrownBy(() -> SourceInputs.address("/srv/app.git", false))
                .isInstanceOf(SourceInputs.NotAllowed.class);
    }

    @Test
    void aBranchIsAlwaysNamedInFull() {
        assertThat(SourceInputs.branch("porelo/task-1")).isEqualTo("refs/heads/porelo/task-1");
        assertThat(SourceInputs.branch("+main"))
                .as("in full a plus is part of the name and forces nothing")
                .isEqualTo("refs/heads/+main");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-d", "a..b", "a b", "a:b", "a.lock", "@", "a\u202eb"})
    void aNameGitWouldReadAsSomethingElseIsNoBranch(final String branch) {
        assertThatThrownBy(() -> SourceInputs.branch(branch))
                .isInstanceOf(SourceInputs.NotAllowed.class);
    }

    @Test
    void onlyAFullCommitIdIsACommit() {
        assertThatCode(() -> SourceInputs.commit("a".repeat(40))).doesNotThrowAnyException();
        assertThatCode(() -> SourceInputs.commit("0".repeat(64))).doesNotThrowAnyException();
        for (final String each :
                List.of(
                        "",
                        "HEAD",
                        "a".repeat(39),
                        "A".repeat(40),
                        "a".repeat(41),
                        "-".repeat(40))) {
            assertThatThrownBy(() -> SourceInputs.commit(each))
                    .as(each)
                    .isInstanceOf(SourceInputs.NotAllowed.class);
        }
    }

    @Test
    void gitMaySpeakOnlyTheProtocolOfTheAddress() {
        assertThat(SourceInputs.environment("https://forge.example/a/b"))
                .containsEntry("GIT_ALLOW_PROTOCOL", "https");
        assertThat(SourceInputs.environment("git@forge.example:a/b"))
                .containsEntry("GIT_ALLOW_PROTOCOL", "ssh");
        assertThat(SourceInputs.environment("/srv/app.git"))
                .containsEntry("GIT_ALLOW_PROTOCOL", "file");
        assertThat(SourceInputs.OPTIONS).containsExactly("-c", "protocol.ext.allow=never");
    }
}
