package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link DefaultNames} on records written by hand. */
class DefaultNamesTest {

    @TempDir Path state;

    /** Harm: a checkout is proposed under another name than the one its work already has. */
    @Test
    void aCheckoutKeepsTheNameItIsRecordedUnder() throws IOException {
        record(
                """
                [{"name":"shop","upstream":"/work/other"},
                 {"name":"till","upstream":"/work/shop"}]""");

        assertThat(new DefaultNames(state).nameFor("/work/shop")).isEqualTo("till");
    }

    /** Harm: two repositories get one name, and one's work is taken for the other's. */
    @Test
    void aCheckoutNotRecordedGetsTheNextFreeName() throws IOException {
        record(
                """
                [{"name":"shop","upstream":"/a/shop"},
                 {"name":"shop-2","upstream":"/b/shop"}]""");

        assertThat(new DefaultNames(state).nameFor("/c/shop")).isEqualTo("shop-3");
        assertThat(new DefaultNames(state).nameFor("/c/default"))
                .as("the project's own name is no repository's")
                .isEqualTo("default-2");
    }

    /** Harm: an entry the project's file leaves out names the checkout all the same. */
    @Test
    void anEntryTheProjectsFileCannotHoldGivesNoCheckoutItsName() throws IOException {
        record("[{\"name\":\"Shop!\",\"upstream\":\"/work/shop\"}]");

        assertThat(new DefaultNames(state).nameFor("/work/shop")).isEqualTo("shop");
    }

    /** Harm: a checkout whose recorded address may hold a password goes on under a new name. */
    @Test
    void aCheckoutRecordedWithAnAddressWhosePasswordCannotBeToldApartIsRefused()
            throws IOException {
        record(
                """
                [{"name":"shop","upstream":"/work/shop",
                  "remote":"https://person:se@cret@host.example/shop.git"}]""");

        assertThatThrownBy(() -> new DefaultNames(state).nameFor("/work/shop"))
                .isInstanceOf(UnclearAddress.class)
                .hasMessageContaining("shop")
                .hasMessageNotContaining("cret");
        assertThat(new DefaultNames(state).nameFor("/other/shop"))
                .as("another checkout does not get the name")
                .isEqualTo("shop-2");
    }

    @Test
    void withoutARecordTheFoldersNameIsTaken() {
        assertThat(new DefaultNames(state).nameFor("/work/shop")).isEqualTo("shop");
    }

    /** Harm: a record that does not read counts as empty, and a taken name is given again. */
    @Test
    void aRecordThatDoesNotReadIsRefused() throws IOException {
        record("[{");

        assertThatThrownBy(() -> new DefaultNames(state).nameFor("/work/shop"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be read from");
    }

    private void record(final String text) throws IOException {
        final Path file = new DefaultNames(state).record();
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
