package org.fuin.porelo.app.vault;

/**
 * Runs {@code porelo vault relay} alone, in a process of its own, for a test that starts it where a
 * task's start would: the command line's own entry opens the account's paths, which a test's
 * process is refused.
 */
final class RelayMain {

    private RelayMain() {}

    /**
     * Runs the relay.
     *
     * @param args What {@code porelo vault relay} takes.
     */
    public static void main(final String[] args) {
        final VaultRelayCommand relay = new VaultRelayCommand();
        // Only the host's processes are asked, whether --bind-in's is still the task's: paths
        // under the temporary directory, never the account's, and nothing is written there.
        final java.nio.file.Path scratch =
                java.nio.file.Path.of(System.getProperty("java.io.tmpdir"));
        relay.setContext(
                new org.fuin.porelo.app.base.PoreloContext(
                                new org.fuin.porelo.core.process.ProcessCommandRunner(),
                                new org.fuin.porelo.app.kernel.PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(
                                                name -> null, scratch),
                                        scratch.resolve("bin")),
                                command -> 1)
                        .withRuntimes(org.fuin.porelo.runtime.Podman::of));
        System.exit(new picocli.CommandLine(relay).execute(args));
    }
}
