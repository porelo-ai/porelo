package org.fuin.porelo.app.gate;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.gate.review.CommentCheck;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.ForgeReview;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.ProfileReading;
import org.fuin.porelo.gate.review.ProfileWriting;
import org.fuin.porelo.gate.review.PullRequestPinning;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.ReviewPlace;
import org.fuin.porelo.gate.review.ReviewPlaces;

/**
 * Finds a pull request's place by its address: one {@link PullRequestPlace} for every pull request
 * at a forge instance this machine knows and reads, its adapter installed. Nothing is kept: each
 * question reads the project settings again, so a changed comment setting holds from the next run
 * on.
 */
public final class PullRequestPlaces implements ReviewPlaces {

    /** Finds an instance using the asking project's reviews settings. */
    @FunctionalInterface
    public interface Instances {
        /** Resolves the address in the named project. */
        Optional<ForgeInstance> of(URI url, String project) throws PlaceUnreadable;
    }

    private final Instances forges;
    private final Predicate<String> installed;
    private final Function<String, ForgeReview> adapters;
    private final Function<ForgeReview, PullRequestPinning> pinnings;
    private final ProfileReading reading;
    private final CommentCheck check;
    private final ProfileWriting writing;
    private final ReleasedSender.Credentials credentials;
    private final Predicate<String> author;
    private final PullRequestPlace.AuthorPins authors;

    /**
     * Constructor.
     *
     * @param forges The forge instances this machine knows.
     * @param installed Whether a forge adapter of a name is installed.
     * @param adapters A forge adapter's review calls, by its name.
     * @param pinnings Fetches and pins a pull request's head into a reviewer's gate, through a
     *     forge adapter's review calls.
     * @param reading The one input path for profile documents.
     * @param check The check of each comment against the pinned push.
     * @param writing The one writer of profile 2.
     * @param credentials Lends a forge's read credential for a pin's facts.
     * @param author Whether a task is the pull request's author, whose head its own gate sent.
     * @param authors Pins an author at its own pull request.
     */
    public PullRequestPlaces(
            final Instances forges,
            final Predicate<String> installed,
            final Function<String, ForgeReview> adapters,
            final Function<ForgeReview, PullRequestPinning> pinnings,
            final ProfileReading reading,
            final CommentCheck check,
            final ProfileWriting writing,
            final ReleasedSender.Credentials credentials,
            final Predicate<String> author,
            final PullRequestPlace.AuthorPins authors) {
        this.forges = Objects.requireNonNull(forges, "forges");
        this.installed = Objects.requireNonNull(installed, "installed");
        this.adapters = Objects.requireNonNull(adapters, "adapters");
        this.pinnings = Objects.requireNonNull(pinnings, "pinnings");
        this.reading = Objects.requireNonNull(reading, "reading");
        this.check = Objects.requireNonNull(check, "check");
        this.writing = Objects.requireNonNull(writing, "writing");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        this.author = Objects.requireNonNull(author, "author");
        this.authors = Objects.requireNonNull(authors, "authors");
    }

    @Override
    public Optional<ReviewPlace> named(final String name, final String task, final String project) {
        final PullRequestRef ref;
        try {
            ref = PullRequestRef.of(new URI(name));
        } catch (URISyntaxException | IllegalArgumentException ex) {
            return Optional.empty();
        }
        try {
            return Optional.of(place(ref, project));
        } catch (PlaceUnreadable ex) {
            return Optional.empty();
        }
    }

    /**
     * Returns a pull request's place, or why there is none.
     *
     * @param ref The pull request.
     * @return Its place.
     * @throws PlaceUnreadable {@code UnknownForge} when the machine knows no forge at its host or
     *     cannot resolve its instance, {@code ForgeAdapterMissing} when the entry's adapter is not
     *     installed.
     */
    public PullRequestPlace place(final PullRequestRef ref, final String project)
            throws PlaceUnreadable {
        final Optional<ForgeInstance> found = forges.of(ref.url(), project);
        if (found.isEmpty()) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNKNOWN_FORGE,
                    "no installed adapter describes a review service at "
                            + ref.url().getRawAuthority());
        }
        return place(ref, found.get());
    }

    /** Builds a place from the instance checked before a task exists. */
    public PullRequestPlace place(final PullRequestRef ref, final ForgeInstance instance)
            throws PlaceUnreadable {
        final String adapter = instance.adapter();
        if (!installed.test(adapter)) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.FORGE_ADAPTER_MISSING,
                    "the forge adapter " + adapter + " is not installed");
        }
        final ForgeReview forge = adapters.apply(adapter);
        return new PullRequestPlace(
                ref,
                instance,
                pinnings.apply(forge),
                forge,
                reading,
                check,
                writing,
                credentials,
                author,
                authors);
    }

    /** Resolves a project's review instance without opening the vault. */
    public static Instances instances(final PoreloContext context) {
        return (url, project) ->
                Optional.of(instance(context, url, GateSupport.byName(context, project).reviews()));
    }

    /**
     * Resolves a review address from project settings, credential records and installed describes.
     */
    public static ForgeInstance instance(
            final PoreloContext context,
            final URI url,
            final org.fuin.porelo.core.project.@org.jspecify.annotations.Nullable ServiceInstance
                    named)
            throws PlaceUnreadable {
        try {
            final var service = new NeedCredentials(context).reviewInstance(url, named);
            return new ForgeInstance(
                    java.util.Objects.requireNonNull(url.getHost()),
                    service.adapter(),
                    org.fuin.porelo.gate.review.CommentReading.valueOf(service.comments().name()),
                    service);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            // The contract has no reason of its own for two instances at one address: the detail
            // names them, the reason is the nearest one.
            throw new PlaceUnreadable(
                    "INSTANCE_AMBIGUOUS".equals(ex.outcome())
                            ? PlaceUnreadable.Reason.UNREACHABLE
                            : PlaceUnreadable.Reason.UNKNOWN_FORGE,
                    String.valueOf(ex.getMessage()));
        }
    }
}
