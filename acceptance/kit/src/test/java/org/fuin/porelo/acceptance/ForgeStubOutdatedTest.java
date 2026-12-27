package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The page the stub forge gives for a thread on lines that changed since. */
class ForgeStubOutdatedTest {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Test
    void onlyAnOutdatedThreadIsMarkedAndNamesTheCommitItWasWrittenAgainst() {
        final String page =
                ForgeStub.forgeItem(
                        ForgeStub.fixture(ForgeStub.FORGE_PAGE),
                        "https://forge.example/shop/app/pull/7",
                        "hubot",
                        "9100000001",
                        false,
                        "Still needed?");
        assertThat(page).doesNotContain("porelo/outdated").doesNotContain("originalRevisionId");

        assertThat(ForgeStub.outdated(page, COMMIT).replaceAll("\\s", ""))
                .contains("\"porelo/outdated\":true")
                .contains("\"porelo/originalRevisionId\":\"" + COMMIT + "\"")
                .contains("\"porelo/threadId\":\"9100000001\"")
                .doesNotContain("\"fixes\"");
    }
}
