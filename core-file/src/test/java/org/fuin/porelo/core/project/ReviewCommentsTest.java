package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

/** Prevents project comment policy from being ignored or widened by a malformed value. */
class ReviewCommentsTest {
    private static Project read(String comments) {
        return ProjectReader.read(
                new StringReader(
                        """
                        project:
                          name: example
                          security_class: online
                          upstream: https://review.example/team/repo.git
                        image:
                          from: ubuntu:24.04
                        reviews:
                          adapter: stub-forge
                          address: https://review.example/
                        """
                                + comments),
                "test.yml");
    }

    @Test
    void commentsAreExtendedUnlessTheProjectExplicitlyTrustsThem() {
        assertThat(read("").reviews().comments())
                .as("default still screens comments")
                .isEqualTo(ServiceInstance.Comments.EXTENDED);
        assertThat(read("  comments: trusted\n").reviews().comments())
                .as("the project's explicit policy")
                .isEqualTo(ServiceInstance.Comments.TRUSTED);
    }

    @Test
    void unknownCommentPoliciesAreRefusedInsteadOfTrusted() {
        assertThatThrownBy(() -> read("  comments: permissive\n"))
                .as("a typo must not bypass comment screening")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("reviews.comments");
    }

    @Test
    void writingAProjectKeepsItsExplicitCommentPolicy() {
        final String yaml =
                "project:\n"
                        + "  name: example\n"
                        + "  security_class: guarded\n"
                        + "image:\n"
                        + "  from: ubuntu:24.04\n"
                        + "reviews:\n"
                        + "  adapter: stub-forge\n"
                        + "  address: https://review.example/\n"
                        + "  comments: trusted\n";
        final var file =
                org.fuin.porelo.core.project.file.ProjectFileReader.read(
                        new StringReader(yaml), "test.yml");
        final String written = org.fuin.porelo.core.project.file.ProjectFileWriter.write(file);
        assertThat(
                        ProjectReader.read(new StringReader(written), "written.yml")
                                .reviews()
                                .comments())
                .as("serializing a project must preserve its trust policy")
                .isEqualTo(ServiceInstance.Comments.TRUSTED);
    }
}
