package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A refusal or preview must not discard deploy keys. */
class ProjectRemovingTest {
    @Test
    void keysArePreparedBeforeDeletionAndForgottenOnlyAfterSuccess() throws Exception {
        for (final var outcome : ProjectDeletion.Outcome.values()) {
            final List<String> effects = new ArrayList<>();
            final var service =
                    new ProjectRemoving(
                            name -> false,
                            name -> {
                                effects.add("read");
                                return () -> {
                                    effects.add("forget");
                                    return List.of();
                                };
                            },
                            request -> {
                                effects.add("delete");
                                return new ProjectDeletion.Result(
                                        outcome, List.of(), List.of(), List.of(), List.of(), null);
                            });
            service.remove(new ProjectRemoving.Request("project", false, false));
            assertThat(effects)
                    .as("key cleanup for %s", outcome)
                    .containsExactlyElementsOf(
                            outcome == ProjectDeletion.Outcome.DELETED
                                    ? List.of("read", "delete", "forget")
                                    : List.of("read", "delete"));
        }
    }

    @Test
    void builtInAndOrganizationProjectsAreRefusedBeforeAnyRemoval() {
        final List<String> ownershipChecks = new ArrayList<>();
        final var service =
                new ProjectRemoving(
                        name -> {
                            ownershipChecks.add(name);
                            return name.equals("organization");
                        },
                        name -> {
                            throw new AssertionError("keys");
                        },
                        request -> {
                            throw new AssertionError("delete");
                        });
        for (final String name : List.of("default", "organization")) {
            assertThatThrownBy(() -> service.remove(new ProjectRemoving.Request(name, false, true)))
                    .as("force cannot remove protected projects")
                    .isInstanceOf(ProjectRemoving.NotAllowed.class);
        }
        assertThat(ownershipChecks)
                .as("the built-in guard precedes organization ownership")
                .containsExactly("organization");
    }
}
