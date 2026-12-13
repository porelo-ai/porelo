package org.fuin.porelo.app;

import picocli.CommandLine.Command;

/**
 * The {@code porelo feature} command group: holding a part of the installation against its removal.
 */
@Command(
        name = "feature",
        mixinStandardHelpOptions = true,
        description =
                "Holds a feature of the installation against its removal, and shows who holds it.",
        subcommands = {
            FeatureHoldersCommand.class,
            FeatureHoldCommand.class,
            FeatureTakeCommand.class,
            FeatureGiveBackCommand.class,
            FeatureKeepCommand.class
        })
public class FeatureCommand {}
