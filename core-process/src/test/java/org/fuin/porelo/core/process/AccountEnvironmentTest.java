package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.UnaryOperator;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;

/**
 * Harm: on Windows a key is looked for in an agent of another program that KeePassXC never uses.
 */
class AccountEnvironmentTest {

    private static final UnaryOperator<String> SET = name -> "set-" + name;

    @Test
    void onWindowsTheAgentIsWindowsOwnWhateverTheVariableSays() {
        final UnaryOperator<String> read = AccountEnvironment.of(HostSystem.WINDOWS, SET);

        assertThat(read.apply("SSH_AUTH_SOCK")).isEqualTo("\\\\.\\pipe\\openssh-ssh-agent");
        assertThat(read.apply("APPDATA")).isEqualTo("set-APPDATA");
    }

    @Test
    void elsewhereTheVariableNamesIt() {
        assertThat(AccountEnvironment.of(HostSystem.MACOS, SET).apply("SSH_AUTH_SOCK"))
                .isEqualTo("set-SSH_AUTH_SOCK");
        assertThat(AccountEnvironment.of(HostSystem.LINUX, SET).apply("SSH_AUTH_SOCK"))
                .isEqualTo("set-SSH_AUTH_SOCK");
    }
}
