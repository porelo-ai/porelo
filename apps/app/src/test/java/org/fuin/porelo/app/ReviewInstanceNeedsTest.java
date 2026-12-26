package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prevents a review from choosing an instance or credential belonging to another use. */
class ReviewInstanceNeedsTest {
    @TempDir Path dir;
    private static final URI PR = URI.create("https://review.example:8443/team/repo/pull/1");

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                args -> 0);
    }

    private static Credential token(String id, String adapter, String origin, String function) {
        return new Credential(
                id,
                new Credential.Instance(adapter, origin, null),
                function == null ? null : new Credential.Scope("review", List.of(function)),
                NeedCredentials.PERSON,
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    private NeedCredentials needs(
            List<Credential> credentials, List<ForgeAdapters.Described> adapters) {
        return new NeedCredentials(
                context(), () -> new CredentialRegistry(credentials), () -> adapters);
    }

    @Test
    void theProjectsInstanceWinsOverOtherAdaptersAtTheSameOrigin() {
        final ServiceInstance project =
                new ServiceInstance("chosen", "https://review.example:8443/", "chosen-token");
        final NeedCredentials needs =
                needs(List.of(token("other-token", "other", project.address(), null)), List.of());
        assertThat(needs.reviewInstance(PR, project))
                .as("the project settles the adapter and credential")
                .isEqualTo(project);
    }

    @Test
    void anInstanceAtAnotherPortNeverAnswersThePullRequest() {
        final NeedCredentials needs =
                needs(
                        List.of(token("default-port", "other", "https://review.example/", null)),
                        List.of());
        assertThatThrownBy(() -> needs.reviewInstance(PR, null))
                .as("origin includes the port")
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("8443");
    }

    @Test
    void aLegacyForgeFileNeverNamesAnInstance() throws Exception {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().xdg().config());
        Files.writeString(
                context.paths().xdg().config().resolve("forges.yml"),
                "forges:\n  - host: review.example\n    adapter: legacy\n    comments: trusted\n");
        final NeedCredentials needs =
                new NeedCredentials(context, () -> new CredentialRegistry(List.of()), List::of);
        assertThatThrownBy(() -> needs.reviewInstance(PR, null))
                .as("legacy policy cannot authorize a review")
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("no installed adapter");
    }

    @Test
    void twoCredentialInstancesAreRefusedByBothAdapterNames() {
        final NeedCredentials needs =
                needs(
                        List.of(
                                token("alpha-token", "alpha", "https://review.example:8443/", null),
                                token("beta-token", "beta", "https://review.example:8443/", null)),
                        List.of());
        assertThatThrownBy(() -> needs.reviewInstance(PR, null))
                .as("never choose an adapter by order")
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("alpha")
                .hasMessageContaining("beta");
    }

    private static ForgeAdapters.Described describes(String adapter) {
        return describes(adapter, "https://<host>/");
    }

    private static ForgeAdapters.Described describes(String adapter, String form) {
        return new ForgeAdapters.Described(
                adapter,
                false,
                AdapterDescription.of(
                        adapter,
                        List.of(form),
                        AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "comment",
                                "thread-open",
                                "thread-resolve",
                                "open")),
                null);
    }

    @Test
    void anInstalledDescribeForAnyHostNamesNoReviewInstanceWithoutAVaultOrCredential() {
        assertThatThrownBy(
                        () ->
                                needs(List.of(), List.of(describes("fallback")))
                                        .reviewInstance(PR, null))
                .as("a form for any host never takes a host nothing names")
                .isInstanceOf(org.fuin.porelo.core.credential.CredentialRefusal.class)
                .hasMessageContaining("no installed adapter describes a review service at")
                .hasMessageContaining("fallback could serve");
    }

    @Test
    void anInstalledDescribeNamingTheHostNamesAReviewInstanceWithoutAVaultOrCredential() {
        final var instance =
                needs(
                                List.of(),
                                List.of(
                                        describes("fallback"),
                                        describes("named", "https://review.example:8443/")))
                        .reviewInstance(PR, null);
        assertThat(instance.adapter())
                .as("describe is the final source of instances")
                .isEqualTo("named");
        assertThat(instance.address())
                .as("the original port is preserved")
                .isEqualTo("https://review.example:8443/");
        assertThat(instance.comments())
                .as("inferred instances never grant trust")
                .isEqualTo(ServiceInstance.Comments.EXTENDED);
    }

    // Harm: a call at an organization's own forge, whose token was selected there, is refused once
    // only the forms naming a host take one.
    @Test
    void aForgesOwnAddressIsTakenByTheOneAdapterForAnyHost() {
        final var instance =
                needs(List.of(), List.of(describes("fallback")))
                        .forgeInstance(java.net.URI.create("https://review.example:8443/"));
        assertThat(instance.adapter()).isEqualTo("fallback");
        assertThat(instance.address()).isEqualTo("https://review.example:8443/");
    }

    @Test
    void theProjectsNamedCredentialIsTheOnlyOnePickedForItsWrite() {
        final var chosen = token("chosen-token", "chosen", "https://review.example:8443/", null);
        final var other = token("other-token", "chosen", "https://review.example:8443/", null);
        final var instance =
                new ServiceInstance("chosen", "https://review.example:8443/", chosen.id());
        assertThat(
                        needs(List.of(other, chosen), List.of(describes("chosen")))
                                .review(PR, "comment", instance))
                .as("a named choice prevents the equally narrow credential from being lent")
                .isEqualTo(chosen);
    }

    @Test
    void aCommentExceptionNeverAnswersAThreadResolve() {
        final var only = token("comment-only", "chosen", "https://review.example:8443/", "comment");
        final var instance = new ServiceInstance("chosen", "https://review.example:8443/", null);
        final var needs = needs(List.of(only), List.of(describes("chosen")));
        assertThat(needs.review(PR, "comment", instance))
                .as("the declared operation is allowed")
                .isEqualTo(only);
        assertThatThrownBy(() -> needs.review(PR, "thread-resolve", instance))
                .as("resolving a thread needs its own function")
                .isInstanceOf(org.fuin.porelo.core.credential.NoCredential.class)
                .hasMessageContaining("review: thread-resolve")
                .hasMessageContaining("person");
    }

    @Test
    void collidingReviewCredentialsAreNamedBeforeAnythingCanBePickedOrRead() {
        final var one = token("one-token", "chosen", "https://review.example:8443/", null);
        final var two = token("two-token", "chosen", "https://review.example:8443/", null);
        final var needs =
                needs(List.of(one, two), List.of(describes("chosen")))
                        .checkingPicked(
                                picked -> {
                                    throw new AssertionError("a credential was picked");
                                });
        assertThatThrownBy(
                        () ->
                                needs.review(
                                        PR,
                                        "comment",
                                        new ServiceInstance(
                                                "chosen", "https://review.example:8443/", null)))
                .as("neither equally narrow token may reach an adapter")
                .isInstanceOf(org.fuin.porelo.core.credential.CredentialsCollide.class)
                .hasMessageContaining("one-token")
                .hasMessageContaining("two-token")
                .hasMessageContaining("review: comment")
                .hasMessageContaining("person");
    }
}
