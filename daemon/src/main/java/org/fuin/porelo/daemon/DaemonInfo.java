package org.fuin.porelo.daemon;

import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.daemon.taskcontrol.ContractVersion;
import org.fuin.porelo.contracts.daemon.taskcontrol.InfoAnswer;

/** Says at once that a porelod is there, its version and the version of each contract it serves. */
final class DaemonInfo {

    private DaemonInfo() {}

    /**
     * Answers {@code Info}, asking nothing that could wait.
     *
     * @param contracts What the socket serves.
     * @return The answer.
     */
    static InfoAnswer answer(final DaemonContracts contracts) {
        return InfoAnswer.builder()
                .vendor("fuin.org")
                .product("Porelo")
                .version(PoreloVersion.version())
                .url("https://github.com/porelo-ai/porelo")
                .contracts(
                        contracts.routes().stream()
                                .map(
                                        routes -> {
                                            final Contract contract = routes.contract();
                                            return new ContractVersion(
                                                    contract.contract(), contract.version());
                                        })
                                .toList())
                .build();
    }
}
