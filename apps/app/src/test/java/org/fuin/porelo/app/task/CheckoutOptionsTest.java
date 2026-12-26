package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.ProjectException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The user in an address is never taken for its branch. */
class CheckoutOptionsTest {

    @ParameterizedTest
    @CsvSource(
            nullValues = "-",
            value = {
                "https://forge.example/o/r.git,https://forge.example/o/r.git,-,-",
                "https://forge.example/o/r@main,https://forge.example/o/r,main,-",
                "https://u@forge.example/o/r,https://u@forge.example/o/r,-,-",
                "https://u@forge.example/o/r@main,https://u@forge.example/o/r,main,-",
                "git@host:o/r.git,git@host:o/r.git,-,-",
                "git@host:o/r.git@main=dir,git@host:o/r.git,main,dir",
                "git@host:o/r@release/1.0=dir,git@host:o/r,release/1.0,dir",
                "ssh://git@host:2222/o/r.git@release/1.0,ssh://git@host:2222/o/r.git,release/1.0,-",
                "https://host/o/r.git@a.git@b,https://host/o/r.git,a.git@b,-",
                "ssh://me.git@host/o/r,ssh://me.git@host/o/r,-,-",
                "ssh://me.git@host/o/r@main,ssh://me.git@host/o/r,main,-",
                "https://forge:3000/shop/lib@main,https://forge:3000/shop/lib,main,-",
                "https://forge:3000/shop/lib@feature/x,https://forge:3000/shop/lib,feature/x,-",
                "https://forge:3000/shop/lib@release/1.0,https://forge:3000/shop/lib,release/1.0,-",
                "https://forge:3000/shop/lib@v1.2,https://forge:3000/shop/lib,v1.2,-",
                "https://forge:3000/shop/lib@main=libs.d/x,https://forge:3000/shop/lib,main,libs.d/x",
                "https://forge:3000/shop/lib.git@v1.2/x,https://forge:3000/shop/lib.git,v1.2/x,-",
                "app,app,-,-",
                "app@main=lib,app,main,lib",
                "/srv/r.git=lib,/srv/r.git,-,lib",
            })
    void anAddressItsBranchAndItsDirectoryAreToldApart(
            final String value, final String address, final String branch, final String directory) {
        assertThat(CheckoutOptions.sources(List.of(value)))
                .containsExactly(new ChosenSource(address, branch, directory));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "=dir", "app@", "app=", "--upload-pack=x"})
    void anEmptyPartOrAnOptionIsRefused(final String value) {
        assertThatThrownBy(() -> CheckoutOptions.sources(List.of(value)))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("--source");
    }

    @Test
    void aFolderIsSeenFromWhereThePersonStands() {
        final Path standing = Path.of("/home/you/work");

        assertThat(CheckoutOptions.checkout(null, standing)).isNull();
        assertThat(CheckoutOptions.checkout("both", standing))
                .isEqualTo(new NewCheckout(null, "both"));
        assertThat(CheckoutOptions.checkout("../x/both", standing))
                .isEqualTo(new NewCheckout("/home/you/x", "both"));
        assertThat(CheckoutOptions.checkout("/both", standing))
                .isEqualTo(new NewCheckout("/", "both"));
    }

    // Harm: the start of a password names the checkout's directory, and its rest the branch.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://u:123/marker@h.example/r.git",
                "https://u:123/marker@h.example:8443/r",
                "https://u:123/marker@[2001:db8::1]/r.git",
                "https://u:/marker@h.example/r.git",
                "https://u:123/marker@b@h.example/r.git",
                "https://u:123/marker@b/c@h.example/r.git",
                "https://u:123/marker=x@h.example/r.git",
                "ssh://u:123/marker@h.example/r.git"
            })
    void aPasswordIsNeverSplitIntoADirectoryAndABranch(final String value) {
        assertThatThrownBy(() -> CheckoutOptions.sources(List.of(value)))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(".git")
                .satisfies(
                        ex ->
                                assertThat(ex.getMessage())
                                        .doesNotContain("marker")
                                        .doesNotContain("h.example"));
    }
}
