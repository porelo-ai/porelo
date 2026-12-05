package org.fuin.porelo.app.gate;

import picocli.CommandLine.Command;

/** The {@code porelo forge} command group. */
@Command(
        name = "forge",
        mixinStandardHelpOptions = true,
        description = "Lists installed adapters and the services they describe.",
        subcommands = {ForgeListCommand.class})
public class ForgeCommand {}
