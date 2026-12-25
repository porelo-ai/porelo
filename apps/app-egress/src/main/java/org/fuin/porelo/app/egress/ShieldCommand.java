package org.fuin.porelo.app.egress;

import picocli.CommandLine.Command;

/** The {@code porelo shield} command group. */
@Command(
        name = "shield",
        mixinStandardHelpOptions = true,
        description = "Inspects and changes what a task may reach.",
        subcommands = {
            ShieldReadCommand.class,
            ShieldWatchCommand.class,
            ShieldServeCommand.class,
            ShieldHoldCommand.class,
            ShieldSubscribeCommand.class,
            ShieldSetsCommand.class,
            ShieldEgressCommand.class
        })
public class ShieldCommand {}
