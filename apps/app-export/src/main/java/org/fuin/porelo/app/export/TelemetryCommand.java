package org.fuin.porelo.app.export;

import picocli.CommandLine.Command;

/** The {@code porelo telemetry} command group. */
@Command(
        name = "telemetry",
        mixinStandardHelpOptions = true,
        description = "Chooses what is sent about tasks to a collector of your own.",
        subcommands = TelemetryExportCommand.class)
public class TelemetryCommand {}
