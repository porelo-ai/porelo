package org.fuin.porelo.app.gate;

import picocli.CommandLine.Command;

/** The {@code porelo gate} command group. */
@Command(
        name = "gate",
        mixinStandardHelpOptions = true,
        description = "Reviews and forwards what an agent pushed.",
        subcommands = {
            GateServeCommand.class,
            GatePendingCommand.class,
            GateReviewCommand.class,
            GateCommentCommand.class,
            GateCommentsCommand.class,
            GateResolveCommand.class,
            GateHeldCommand.class,
            GateEditCommand.class,
            GateDecideCommand.class,
            GateApproveCommand.class,
            GateRejectCommand.class,
            GateBackupCommand.class,
            GateRestoreCommand.class,
            GateCheckoutCommand.class,
            GateProtectCommand.class,
            GateCheckCommand.class
        })
public class GateCommand {}
