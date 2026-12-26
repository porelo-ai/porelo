package org.fuin.porelo.app.messaging.parts;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.VaultEntries;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.Chat;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;

final class PartsFakes {
    private PartsFakes() {}

    static org.fuin.porelo.app.messaging.MessageWatch.Parts watch(
            TransportLifecycle.Parts lifecycle,
            List<org.fuin.porelo.runtime.ContainerSummary> tasks,
            java.util.function.Function<
                            org.fuin.porelo.runtime.ContainerSummary,
                            org.fuin.porelo.app.taskstate.TaskIdentities.Result>
                    identities) {
        return new org.fuin.porelo.app.messaging.MessageWatch.Parts(
                lifecycle.paths(),
                lifecycle.runner(),
                lifecycle.limits(),
                () -> lifecycle,
                () ->
                        new org.fuin.porelo.app.messaging.TransportConversations.Parts(
                                lifecycle, project -> true, () -> 7),
                () -> false,
                lifecycle.cache(),
                List::of,
                () ->
                        new org.fuin.porelo.app.messaging.ProjectNames.Read(
                                java.util.Map.of(), java.util.Map.of()),
                () -> tasks,
                () -> tasks,
                lifecycle.recipients(),
                lifecycle.reservations(),
                (project, chat) -> {
                    throw new AssertionError("no moderation lookup");
                },
                (container, project) -> {
                    throw new AssertionError("no signer lookup");
                },
                (container, owner) -> {
                    throw new AssertionError("no signer lookup");
                },
                identities,
                (project, chat) -> java.util.Map.of(),
                container -> false,
                () -> "",
                (mailbox, container, project) -> {
                    throw new AssertionError("no wake");
                },
                Optional::empty,
                (project, scheme) -> java.util.Map.of(),
                org.fuin.porelo.core.project.file.ProjectReader::plain);
    }

    static TransportLifecycle.Parts lifecycle(
            Path dir, Supplier<Optional<VaultFile.Opener>> opener, VaultEntries cache) {
        return lifecycle(
                dir,
                opener,
                cache,
                command -> {
                    throw new AssertionError("no transport may run");
                },
                name -> {
                    throw new AssertionError("no program lookup");
                },
                (container, project) -> {
                    throw new AssertionError("no task lookup");
                });
    }

    /** Lifecycle parts that run transports through the given runner and know the given tasks. */
    static TransportLifecycle.Parts lifecycle(
            Path dir,
            Supplier<Optional<VaultFile.Opener>> opener,
            VaultEntries cache,
            org.fuin.porelo.core.process.CommandRunner runner,
            java.util.function.Function<String, Path> programs,
            TransportLifecycle.Recipients recipients) {
        final PoreloPaths paths =
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin"));
        return new TransportLifecycle.Parts(
                () -> paths,
                runner,
                () -> LimitFactors.DEFAULT,
                () -> new VaultFile(dir.resolve("vault.bin")),
                opener,
                recipients,
                () -> {
                    throw new AssertionError("no reservation");
                },
                List::of,
                (scoped, scheme, project, offline, known) -> scoped,
                programs,
                () -> dir.resolve("hosts"),
                cache,
                feature -> {
                    throw new AssertionError("no feature hold");
                },
                () -> {
                    throw new AssertionError("no credential lookup");
                },
                project -> Set.of(),
                project -> false,
                project -> {
                    throw new AssertionError("no project lookup");
                },
                (project, container) -> new Chat(project, "plan-1"));
    }
}
