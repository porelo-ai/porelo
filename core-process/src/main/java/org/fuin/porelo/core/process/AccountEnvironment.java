package org.fuin.porelo.core.process;

import java.util.function.UnaryOperator;
import org.fuin.porelo.wire.HostSystem;

/** The environment a command of the account reads, with the ssh agent where each system has it. */
public final class AccountEnvironment {

    private static final String AGENT = "SSH_AUTH_SOCK";

    /** The pipe of Windows' own agent; no other one is asked there. */
    private static final String WINDOWS_AGENT = "\\\\.\\pipe\\openssh-ssh-agent";

    private AccountEnvironment() {}

    /**
     * Returns this process's own.
     *
     * @return Reads a variable by its name. On Windows the agent's address is the pipe of Windows'
     *     own agent, whatever the variable says.
     */
    public static UnaryOperator<String> real() {
        return of(HostSystem.current(), System::getenv);
    }

    static UnaryOperator<String> of(final HostSystem system, final UnaryOperator<String> read) {
        return system == HostSystem.WINDOWS
                ? name -> AGENT.equals(name) ? WINDOWS_AGENT : read.apply(name)
                : read;
    }
}
