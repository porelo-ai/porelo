package org.fuin.porelo.organization.forge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The central forge's directory, answered by an installed forge adapter.
 *
 * <p>An account the forge does not know lists no keys when it is asked anonymously: the adapter's
 * {@code NoSuchAccount} is an empty, complete list then. Asked with the token lent it also means
 * that the token may not see the account, so it is "cannot say" there. Whatever else the adapter
 * answers but a plain answer is "cannot say", with one of {@link ForgeDirectory#KINDS}; the
 * adapter's own words and the token never leave.
 *
 * <p>Whose a token is comes from the adapter's review service, which names the account a lent token
 * stands for; an adapter that does not describe it leaves it unsaid.
 */
public final class AdapterForgeDirectory implements ForgeDirectory {

    private static final String NO_ANSWER = "no answer";

    private static final String RATE_LIMITED = "rate limited";

    private static final String ANOTHER_STATUS = "another status";

    private static final String NO_TOKEN = "no token for the organisation's members";

    private static final String BLIND_TOKEN = "the token cannot see the organisation's members";

    private final ForgeAdapter adapter;

    private final String api;

    private final @Nullable String token;

    /** Why the last question on this thread went unanswered; one walk asks on one thread. */
    private final ThreadLocal<@Nullable String> unanswered = new ThreadLocal<>();

    /**
     * Constructor.
     *
     * @param adapter The installed adapter for the forge.
     * @param api The instance's address as the adapter names it, {@code https://<host>}.
     * @param token The token ownership and reach are asked with, or {@code null} for none.
     */
    public AdapterForgeDirectory(
            final ForgeAdapter adapter, final String api, final @Nullable String token) {
        this.adapter = adapter;
        this.api = api;
        this.token = token;
    }

    @Override
    public Optional<Keys> keys(final String login) {
        unanswered.remove();
        if (withheld()) {
            unanswered.set(NO_ANSWER);
            return Optional.empty();
        }
        try {
            return adapter.directory(reader -> keysOf(reader, login));
        } catch (ForgeDirectoryRefused | BuildReaderException | LendingRefused ex) {
            unanswered.set(kind(ex));
            return Optional.empty();
        }
    }

    private Optional<Keys> keysOf(
            final org.fuin.porelo.build.api.InstalledDirectoryReader reader, final String login) {
        final OptionalAccess access = new OptionalAccess(api, token);
        final List<String> authentication;
        try {
            authentication = reader.keys(access, login, DirectoryReader.KeyKind.AUTHENTICATION);
        } catch (ForgeDirectoryRefused ex) {
            // Anonymously the forge shows every public account, so no account is no keys; with the
            // token lent, "the token may not see it" is part of what the adapter says, and that is
            // no proof of no keys.
            if (ex.reason() == ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT && token == null) {
                return Optional.of(new Keys(List.of(), true));
            }
            throw ex;
        }
        final Set<String> merged = new LinkedHashSet<>(authentication);
        try {
            merged.addAll(reader.keys(access, login, DirectoryReader.KeyKind.SIGNING));
        } catch (FunctionNotSupported ex) {
            // The forge lists no signing keys: the authentication keys are all it keeps.
        } catch (ForgeDirectoryRefused | BuildReaderException | LendingRefused ex) {
            // What the list does not show may be a signing key the forge did not say.
            unanswered.set(kind(ex));
            return Optional.of(new Keys(List.copyOf(merged), false));
        }
        return Optional.of(new Keys(List.copyOf(merged), true));
    }

    @Override
    public Optional<Boolean> owns(final String organisation, final String login) {
        unanswered.remove();
        if (token == null) {
            unanswered.set(NO_TOKEN);
            return Optional.empty();
        }
        if (withheld()) {
            unanswered.set(NO_ANSWER);
            return Optional.empty();
        }
        try {
            final DirectoryReader.Role role =
                    adapter.directory(
                            reader ->
                                    reader.membership(
                                            new ForgeAccess(api, token), organisation, login));
            return Optional.of(role == DirectoryReader.Role.OWNER);
        } catch (ForgeDirectoryRefused ex) {
            unanswered.set(
                    ex.reason() == ForgeDirectoryRefused.Reason.NO_SUCH_ORGANIZATION
                            ? BLIND_TOKEN
                            : kind(ex));
            return Optional.empty();
        } catch (BuildReaderException | LendingRefused ex) {
            unanswered.set(kind(ex));
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> cannotSay() {
        return Optional.ofNullable(unanswered.get());
    }

    @Override
    public Optional<Profile> account() {
        if (token == null || !lendable()) {
            return Optional.empty();
        }
        try {
            final org.fuin.porelo.build.api.ReviewAccount account =
                    adapter.review(reader -> reader.account(new ForgeAccess(api, token)));
            return Optional.of(new Profile(account.login(), null, null));
        } catch (ForgeReviewRefused
                | BuildReaderException
                | FunctionNotSupported
                | LendingRefused ex) {
            return Optional.empty();
        }
    }

    @Override
    public TokenAccount tokenAccount() {
        if (token == null) {
            return new TokenAccount(TokenState.NONE, null);
        }
        if (!lendable()) {
            // The review reader lends no token to this address: nothing is asked.
            return new TokenAccount(TokenState.NOT_REACHED, null);
        }
        try {
            final org.fuin.porelo.build.api.ReviewAccount account =
                    adapter.review(reader -> reader.account(new ForgeAccess(api, token)));
            return new TokenAccount(TokenState.ACCEPTED, account.login());
        } catch (ForgeReviewRefused ex) {
            return new TokenAccount(tokenStateOf(ex), null);
        } catch (FunctionNotSupported ex) {
            // An adapter that does not describe account leaves it unsaid: never none, never
            // accepted.
            return new TokenAccount(TokenState.CANNOT_SAY, null);
        } catch (BuildReaderException | LendingRefused ex) {
            // An adapter that is missing, too slow, fails or answers no account with an id and a
            // login did not answer: that is its availability, not a word about the token.
            return new TokenAccount(TokenState.NOT_REACHED, null);
        }
    }

    /**
     * Tells whether this directory's token may not go to its address, so that nothing is asked;
     * without a token there is nothing to withhold.
     */
    private boolean withheld() {
        return token != null && !lendable();
    }

    /**
     * Tells whether a forge reader lends a token to this directory's address at all, the check it
     * makes before anything is sent; any other refusal of the adapter's is its own.
     */
    private boolean lendable() {
        return org.fuin.porelo.build.api.ReviewAddress.isLendable(api);
    }

    /**
     * Maps what the review service's {@code Account} refuses to how the token stands. A reason that
     * {@code Account} does not declare is the adapter failing, and is not reached.
     */
    static TokenState tokenStateOf(final ForgeReviewRefused refused) {
        return switch (refused.reason()) {
            case NO_ACCOUNT -> TokenState.CANNOT_SAY;
            case CREDENTIAL_REFUSED -> TokenState.REFUSED;
            case UNREACHABLE,
                    RATE_LIMITED,
                    NO_SUCH_PULL_REQUEST,
                    NO_SUCH_THREAD,
                    NO_SUCH_REPOSITORY,
                    WRITE_OUTCOME_UNKNOWN,
                    NOT_IN_PROFILE,
                    HEAD_MOVED ->
                    TokenState.NOT_REACHED;
        };
    }

    @Override
    public List<Reach> tokenReach(final String organisation, final String repository) {
        if (token == null) {
            return List.of();
        }
        if (withheld()) {
            return untold();
        }
        try {
            return adapter.directory(
                    reader ->
                            reader
                                    .reach(new ForgeAccess(api, token), organisation, repository)
                                    .stream()
                                    .map(AdapterForgeDirectory::reach)
                                    .toList());
        } catch (ForgeDirectoryRefused
                | BuildReaderException
                | FunctionNotSupported
                | LendingRefused ex) {
            return untold();
        }
    }

    /** Every need, none of which could be told. */
    private static List<Reach> untold() {
        final List<Reach> untold = new ArrayList<>();
        for (final TokenReach.Need need : TokenReach.Need.values()) {
            untold.add(new Reach(need.wire(), need.wire(), ReachState.CANNOT_TELL));
        }
        return List.copyOf(untold);
    }

    private static Reach reach(final TokenReach each) {
        return new Reach(
                each.need().wire(),
                each.permission(),
                switch (each.state()) {
                    case READY -> ReachState.READY;
                    case MISSING -> ReachState.MISSING;
                    case UNKNOWN -> ReachState.CANNOT_TELL;
                });
    }

    @Override
    public Optional<Profile> profile(final String login) {
        if (withheld()) {
            return Optional.empty();
        }
        try {
            final PersonProfile profile =
                    adapter.directory(
                            reader -> reader.profile(new OptionalAccess(api, token), login));
            return Optional.of(new Profile(profile.login(), profile.name(), profile.email()));
        } catch (ForgeDirectoryRefused
                | BuildReaderException
                | FunctionNotSupported
                | LendingRefused ex) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<List<String>> signingKeys(final String login) {
        return list(login, DirectoryReader.KeyKind.SIGNING);
    }

    @Override
    public Optional<List<String>> foundingSigningKeys(final String login) {
        return list(login, DirectoryReader.KeyKind.SIGNING);
    }

    @Override
    public Optional<List<String>> authenticationKeys(final String login) {
        return list(login, DirectoryReader.KeyKind.AUTHENTICATION);
    }

    private Optional<List<String>> list(final String login, final DirectoryReader.KeyKind kind) {
        if (withheld()) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                    adapter.directory(
                            reader -> reader.keys(new OptionalAccess(api, token), login, kind)));
        } catch (FunctionNotSupported ex) {
            return Optional.of(List.of());
        } catch (ForgeDirectoryRefused ex) {
            return ex.reason() == ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT && token == null
                    ? Optional.of(List.of())
                    : Optional.empty();
        } catch (BuildReaderException | LendingRefused ex) {
            return Optional.empty();
        }
    }

    /** Why an answer, or its absence, says nothing: Porelo's words, never the adapter's. */
    private static String kind(final RuntimeException refused) {
        if (refused instanceof ForgeDirectoryRefused directory) {
            return switch (directory.reason()) {
                case RATE_LIMITED -> RATE_LIMITED;
                case UNREACHABLE -> NO_ANSWER;
                case CREDENTIAL_REFUSED,
                        NO_SUCH_ACCOUNT,
                        NO_SUCH_ORGANIZATION,
                        NO_SUCH_REPOSITORY ->
                        ANOTHER_STATUS;
            };
        }
        return NO_ANSWER;
    }
}
