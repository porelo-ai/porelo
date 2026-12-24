package org.fuin.porelo.app.export;

import picocli.CommandLine.Command;

/** The {@code porelo telemetry export} command group. */
@Command(
        name = "export",
        mixinStandardHelpOptions = true,
        description =
                "Sends the event log's lines about a task's life and its numbers to the collectors"
                        + " named here. Nothing is sent until one is added.",
        subcommands = {
            ExportAddCommand.class,
            ExportRemoveCommand.class,
            ExportStatusCommand.class
        })
public class TelemetryExportCommand {}
