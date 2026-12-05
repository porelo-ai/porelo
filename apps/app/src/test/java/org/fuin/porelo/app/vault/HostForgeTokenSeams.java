package org.fuin.porelo.app.vault;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.wire.RootOwnedFile;

/**
 * Sets the forge-token command's seams in a test, from the command's own package, so a test that
 * also sets another area's seams needs none of them to be public.
 */
public final class HostForgeTokenSeams {

    private HostForgeTokenSeams() {}

    /**
     * Gives the command other forge settings and another reader of their ownership and mode.
     *
     * @param issuer The command under test.
     * @param forgeConf Where the host's forge settings are.
     * @param attributes Reads file ownership and mode of the settings.
     */
    public static void settings(
            final HostForgeTokenCommand issuer,
            final Path forgeConf,
            final RootOwnedFile.Attributes attributes) {
        issuer.forgeConf = forgeConf;
        issuer.attributes = attributes;
    }

    /**
     * Makes a gathered transfer's issuer with the test's readings of the host's files and programs.
     *
     * @param context The context the gathering runs in.
     * @param forgeConf Where the host's forge settings are.
     * @param attributes Reads file ownership and mode of the settings.
     * @param taken Checks the host program before it runs.
     * @param found Finds a checked system program.
     * @param declarations Declares the credential and stores its value.
     * @param terminal Whether a terminal is present to ask a passphrase on.
     * @return The issuer.
     */
    public static HostForgeTokenCommand gathering(
            final PoreloContext context,
            final Path forgeConf,
            final RootOwnedFile.Attributes attributes,
            final UnaryOperator<Path> taken,
            final Function<String, Path> found,
            final Function<PoreloContext, CredentialDeclarations> declarations,
            final BooleanSupplier terminal) {
        return HostForgeTokenCommand.gathering(
                context, forgeConf, attributes, taken, found, declarations, terminal);
    }
}
