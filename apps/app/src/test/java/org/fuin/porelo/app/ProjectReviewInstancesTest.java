package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.PullRequestPlaces;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Prevents one project's adapter, credential choice or trust from reaching another project's
 * review.
 */
class ProjectReviewInstancesTest {
    @TempDir Path dir;

    @Test
    void theSamePullRequestUsesTheAskingProjectsInstanceAndCredentialChoice() throws Exception {
        final var context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        args -> 0);
        for (String name : new String[] {"first", "second"}) {
            final Path file = context.paths().projects().defaultProjectFile(name);
            Files.createDirectories(file.getParent());
            Files.writeString(
                    file,
                    """
                    project:
                      name: %s
                      security_class: guarded
                      upstream: https://review.example:8443/team/repo.git
                    image:
                      from: ubuntu:24.04
                    reviews:
                      adapter: %s
                      address: https://review.example:8443/
                      credential: %s-token
                      comments: %s
                    """
                            .formatted(
                                    name,
                                    name,
                                    name,
                                    name.equals("first") ? "trusted" : "extended"));
        }
        final URI pull = URI.create("https://review.example:8443/team/repo/pull/1");
        final var lookup = PullRequestPlaces.instances(context);
        final var first = lookup.of(pull, "first").orElseThrow();
        final var second = lookup.of(pull, "second").orElseThrow();
        assertThat(second.need(pull, "comment", null).credential())
                .as("the second project's credential is retained")
                .isEqualTo("second-token");
        assertThat(second.need(pull, "comment", null).need().instance().adapter())
                .as("the second project's adapter is retained")
                .isEqualTo("second");
        assertThat(second.need(pull, "read", null).need().instance().prefix())
                .as("the origin, port and path survive lookup")
                .isEqualTo(pull.toString());
        assertThat(first.reading())
                .as("the first project's explicit policy")
                .isEqualTo(CommentReading.TRUSTED);
        assertThat(second.reading())
                .as("trust cannot pass between projects")
                .isEqualTo(CommentReading.EXTENDED);
    }
}
