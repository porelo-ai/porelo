package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Harm: git's words for a limit it met are matched in English, and on a machine of another language
 * a change that is too large is called unreadable.
 */
class GitSubprocessLanguageTest {

    @Test
    void aGitWithoutTheAccountsSettingsSpeaksTheLanguageItsWordsAreMatchedIn() throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();

        GitSubprocess.withoutConfig(List.of("printenv"), Duration.ofSeconds(30))
                .streamOrFail(List.of("GIT_CONFIG_NOSYSTEM", "LC_ALL"), output);

        assertThat(output).hasToString("1\nC\n");
    }
}
