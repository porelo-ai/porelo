package org.fuin.porelo.build.api;

import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.adapter.directory.CredentialRefused;
import org.fuin.porelo.contracts.adapter.directory.DirectoryServer;
import org.fuin.porelo.contracts.adapter.directory.HostKeysAnswer;
import org.fuin.porelo.contracts.adapter.directory.HostKeysRequest;
import org.fuin.porelo.contracts.adapter.directory.InstallationAnswer;
import org.fuin.porelo.contracts.adapter.directory.InstallationRequest;
import org.fuin.porelo.contracts.adapter.directory.KeysAnswer;
import org.fuin.porelo.contracts.adapter.directory.KeysRequest;
import org.fuin.porelo.contracts.adapter.directory.MembershipAnswer;
import org.fuin.porelo.contracts.adapter.directory.MembershipRequest;
import org.fuin.porelo.contracts.adapter.directory.MembershipRole;
import org.fuin.porelo.contracts.adapter.directory.NoSuchAccount;
import org.fuin.porelo.contracts.adapter.directory.NoSuchOrganization;
import org.fuin.porelo.contracts.adapter.directory.NoSuchRepository;
import org.fuin.porelo.contracts.adapter.directory.ProfileAnswer;
import org.fuin.porelo.contracts.adapter.directory.ProfileRequest;
import org.fuin.porelo.contracts.adapter.directory.RateLimited;
import org.fuin.porelo.contracts.adapter.directory.ReachAnswer;
import org.fuin.porelo.contracts.adapter.directory.ReachRequest;
import org.fuin.porelo.contracts.adapter.directory.ReachableAnswer;
import org.fuin.porelo.contracts.adapter.directory.ReachableRequest;
import org.fuin.porelo.contracts.adapter.directory.RepositoriesAnswer;
import org.fuin.porelo.contracts.adapter.directory.RepositoriesRequest;
import org.fuin.porelo.contracts.adapter.directory.RevisionAnswer;
import org.fuin.porelo.contracts.adapter.directory.RevisionRequest;
import org.fuin.porelo.contracts.adapter.directory.Unreachable;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.jspecify.annotations.Nullable;

/** Answers the directory contract from an adapter's reader. */
final class DirectoryAnswers implements DirectoryServer {

    private final DirectoryReader reader;

    /**
     * Constructor.
     *
     * @param reader What answers.
     */
    DirectoryAnswers(final DirectoryReader reader) {
        this.reader = reader;
    }

    @Override
    public ProfileAnswer profile(final Call<ProfileRequest> call) {
        final ProfileRequest asked = call.request();
        final OptionalAccess access = Parameters.optionalAccess(asked.api(), asked.token());
        final String login = Parameters.required(asked.login(), "login");
        final PersonProfile profile =
                answering(access.token(), () -> reader.profile(access, login));
        return new ProfileAnswer(profile.login(), profile.name(), profile.email());
    }

    @Override
    public KeysAnswer keys(final Call<KeysRequest> call) {
        final KeysRequest asked = call.request();
        final OptionalAccess access = Parameters.optionalAccess(asked.api(), asked.token());
        final String login = Parameters.required(asked.login(), "login");
        final DirectoryReader.KeyKind kind = DirectoryReader.KeyKind.valueOf(asked.kind().name());
        final List<String> keys = answering(access.token(), () -> reader.keys(access, login, kind));
        return new KeysAnswer(keys.stream().map(Dispatch::ed25519).toList());
    }

    @Override
    public HostKeysAnswer hostKeys(final Call<HostKeysRequest> call) {
        final String api = Parameters.required(call.request().api(), "api");
        return new HostKeysAnswer(
                answering(null, () -> reader.hostKeys(api)).stream()
                        .map(Dispatch::hostKey)
                        .toList());
    }

    @Override
    public MembershipAnswer membership(final Call<MembershipRequest> call) {
        final MembershipRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String organization = Parameters.required(asked.organization(), "organization");
        final String login = Parameters.optional(asked.login(), "login");
        final DirectoryReader.Role role =
                answering(access.token(), () -> reader.membership(access, organization, login));
        return new MembershipAnswer(MembershipRole.valueOf(role.name()));
    }

    @Override
    public ReachAnswer reach(final Call<ReachRequest> call) {
        final ReachRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String organization = Parameters.required(asked.organization(), "organization");
        final String repository = Parameters.required(asked.repository(), "repository");
        final List<TokenReach> reach =
                answering(access.token(), () -> reader.reach(access, organization, repository));
        if (!reach.stream()
                .map(TokenReach::need)
                .toList()
                .equals(List.of(TokenReach.Need.values()))) {
            throw new Failed(
                    "The adapter answered a reach that is not one entry per need, in the order"
                            + " members, administration, contents, workflows");
        }
        return new ReachAnswer(reach.stream().map(ForgeMapper::reach).toList());
    }

    @Override
    public RepositoriesAnswer repositories(final Call<RepositoriesRequest> call) {
        final RepositoriesRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String organization = Parameters.required(asked.organization(), "organization");
        final String cursor = Parameters.optional(asked.cursor(), "cursor");
        final RepositoryPage page =
                answering(access.token(), () -> reader.repositories(access, organization, cursor));
        return new RepositoriesAnswer(
                page.repositories().stream().map(ForgeMapper::repository).toList(), page.cursor());
    }

    @Override
    public InstallationAnswer installation(final Call<InstallationRequest> call) {
        final InstallationRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        return new InstallationAnswer(answering(access.token(), () -> reader.installation(access)));
    }

    @Override
    public RevisionAnswer revision(final Call<RevisionRequest> call) {
        final RevisionRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String repository = Parameters.required(asked.repository(), "repository");
        final String commit =
                DirectoryAnswers.<@Nullable String>answering(
                        access.token(), () -> reader.revision(access, repository));
        return new RevisionAnswer(commit == null ? null : Dispatch.commit(commit));
    }

    @Override
    public ReachableAnswer reachable(final Call<ReachableRequest> call) {
        final ReachableRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String search = Parameters.optional(asked.search(), "search");
        final String cursor = Parameters.optional(asked.cursor(), "cursor");
        final ReachablePage page =
                answering(access.token(), () -> reader.reachable(access, search, cursor));
        return new ReachableAnswer(
                page.repositories().stream().map(ForgeMapper::reachable).toList(), page.cursor());
    }

    private static <T extends @Nullable Object> T answering(
            final @Nullable String token, final Supplier<T> call) {
        return Dispatch.answering(token, DirectoryAnswers::refusal, call);
    }

    private static @Nullable ContractException refusal(final RuntimeException failure) {
        if (!(failure instanceof ForgeDirectoryRefused refused)) {
            return null;
        }
        return switch (refused.reason()) {
            case RATE_LIMITED -> new RateLimited(refused.retryAfterSeconds());
            case CREDENTIAL_REFUSED -> new CredentialRefused();
            case NO_SUCH_ACCOUNT -> new NoSuchAccount();
            case NO_SUCH_ORGANIZATION -> new NoSuchOrganization();
            case NO_SUCH_REPOSITORY -> new NoSuchRepository();
            case UNREACHABLE -> new Unreachable();
        };
    }
}
