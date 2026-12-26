package org.fuin.porelo.app.messaging.parts;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.account.VaultCache;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.messaging.MessageWatch;
import org.fuin.porelo.app.messaging.MessagingParts;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.ContainerSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessageWatchPartsTest {
    @Test
    void siblingAddressesUseVerifiedProjectIdentityRatherThanContainerSpelling(@TempDir Path dir) {
        final var lifecycle = PartsFakes.lifecycle(dir, Optional::empty, new VaultCache());
        final List<ContainerSummary> tasks =
                List.of(
                        new ContainerSummary("porelo-web-other", "running", "", "web", null),
                        new ContainerSummary(
                                "porelo-foreign-encoded", "running", "", "foreign", null));
        final var parts =
                PartsFakes.watch(
                        lifecycle,
                        tasks,
                        task ->
                                new TaskIdentities.Found(
                                        new TaskIdentity(
                                                TaskIdentity.Format.ENCODED,
                                                task.name().equals("porelo-web-other")
                                                        ? "foreign"
                                                        : "web",
                                                task.name().equals("porelo-web-other")
                                                        ? "intruder"
                                                        : "colleague",
                                                task.name(),
                                                "recorded")));
        final Project project =
                Project.builder()
                        .name("web")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("base")
                        .imageSnippet(null)
                        .mail(new Mail(List.of(), Map.of("relay", Map.of()), false))
                        .build();

        try (MessageWatch watch = MessagingParts.watch(parts, Duration.ZERO)) {
            assertThat(watch.withSiblings(project, "porelo-web-self").peers())
                    .as("only a verified sibling receives a conversation address")
                    .filteredOn(peer -> !Mail.PEOPLE.equals(peer.name()))
                    .extracting(Mail.Peer::name, Mail.Peer::address)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("colleague", "relay:"));
        }
    }
}
