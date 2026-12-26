package org.fuin.porelo.app.base;

import java.nio.file.Path;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.RealAccount;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;

/**
 * Builds {@link PoreloContext#UNSET}: every command's context until it is given one, and the real
 * context in a test's JVM, refusing as soon as anything in it is used.
 */
final class RefusedContext {

    /**
     * What stands for the paths: no path of anybody's, so a slip past {@link PoreloContext#paths()}
     * finds nothing real either.
     */
    static final PoreloPaths PATHS = paths();

    /** The reader sentinel refused by the context before any project file can be read. */
    static final ProjectReader PROJECT_READER = ProjectReader.plain();

    private RefusedContext() {}

    private static PoreloPaths paths() {
        final Path nowhere = Path.of("/nonexistent/porelo-refused");
        return new PoreloPaths(
                new XdgPaths(nowhere, nowhere, nowhere, nowhere, nowhere),
                nowhere,
                nowhere,
                nowhere);
    }

    /**
     * Returns the refusing context.
     *
     * @param recognizesTasks Whether a task is recognized only by its recorded id, as in the real
     *     one.
     * @return The context.
     */
    static PoreloContext context(final boolean recognizesTasks) {
        final PoreloContext context =
                new PoreloContext(
                        command -> {
                            throw refusal("its runner, for " + command.arguments().getFirst());
                        },
                        PATHS,
                        arguments -> {
                            throw refusal("its terminal");
                        },
                        name -> {
                            throw refusal("its environment, for " + name);
                        },
                        recognizesTasks,
                        prompt -> {
                            throw refusal("its passphrase prompt");
                        },
                        new StandardInput(
                                new java.io.InputStream() {
                                    @Override
                                    public int read() {
                                        throw refusal("its standard input");
                                    }
                                },
                                false),
                        () -> {
                            throw refusal("its machine name");
                        },
                        new HostVaultAccess() {
                            @Override
                            public void keep(final byte[] share) {
                                throw refusal("its host vault");
                            }

                            @Override
                            public boolean isOpen() {
                                throw refusal("its host vault");
                            }

                            @Override
                            public byte[] share() {
                                throw refusal("its host vault");
                            }

                            @Override
                            public boolean forget() {
                                throw refusal("its host vault");
                            }
                        },
                        // Its limits and settings too: a default read here would be the account's
                        // own
                        // in silence, where everything else refuses.
                        () -> {
                            throw refusal("its account settings");
                        });
        return context.withProjectReader(PROJECT_READER);
    }

    /**
     * Returns the error a use of the refusing context throws.
     *
     * @param what What was used.
     * @return The error.
     */
    static Error refusal(final String what) {
        return RealAccount.refusal("PoreloContext.real(): " + what);
    }
}
