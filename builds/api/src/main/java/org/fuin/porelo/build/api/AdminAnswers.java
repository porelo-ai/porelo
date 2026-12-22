package org.fuin.porelo.build.api;

import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.adapter.admin.AddDeployKeyAnswer;
import org.fuin.porelo.contracts.adapter.admin.AddDeployKeyRequest;
import org.fuin.porelo.contracts.adapter.admin.AdminServer;
import org.fuin.porelo.contracts.adapter.admin.CreateRepositoryAnswer;
import org.fuin.porelo.contracts.adapter.admin.CreateRepositoryRequest;
import org.fuin.porelo.contracts.adapter.admin.CredentialRefused;
import org.fuin.porelo.contracts.adapter.admin.DeployKeysAnswer;
import org.fuin.porelo.contracts.adapter.admin.DeployKeysRequest;
import org.fuin.porelo.contracts.adapter.admin.NoSuchOrganization;
import org.fuin.porelo.contracts.adapter.admin.NoSuchRepository;
import org.fuin.porelo.contracts.adapter.admin.RateLimited;
import org.fuin.porelo.contracts.adapter.admin.RemoveDeployKeyAnswer;
import org.fuin.porelo.contracts.adapter.admin.RemoveDeployKeyRequest;
import org.fuin.porelo.contracts.adapter.admin.Unreachable;
import org.fuin.porelo.contracts.adapter.admin.WriteOutcomeUnknown;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.jspecify.annotations.Nullable;

/** Answers the administration contract from an adapter's writer. */
final class AdminAnswers implements AdminServer {

    private final AdminWriter writer;

    /**
     * Constructor.
     *
     * @param writer What answers.
     */
    AdminAnswers(final AdminWriter writer) {
        this.writer = writer;
    }

    @Override
    public DeployKeysAnswer deployKeys(final Call<DeployKeysRequest> call) {
        final DeployKeysRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String repository = Parameters.required(asked.repository(), "repository");
        final List<DeployKey> keys =
                Dispatch.answering(
                        access.token(),
                        AdminAnswers::readRefusal,
                        () -> writer.deployKeys(access, repository));
        return new DeployKeysAnswer(keys.stream().map(ForgeMapper::deployKey).toList());
    }

    @Override
    public AddDeployKeyAnswer addDeployKey(final Call<AddDeployKeyRequest> call) {
        final AddDeployKeyRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String repository = Parameters.required(asked.repository(), "repository");
        final String title = Parameters.required(asked.title(), "title");
        final String key = Parameters.required(asked.key(), "key");
        final DeployKeyAdded added =
                written(
                        access,
                        () ->
                                writer.addDeployKey(
                                        access, repository, title, key, asked.readOnly()));
        return new AddDeployKeyAnswer(added.id(), added.added());
    }

    @Override
    public RemoveDeployKeyAnswer removeDeployKey(final Call<RemoveDeployKeyRequest> call) {
        final RemoveDeployKeyRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String repository = Parameters.required(asked.repository(), "repository");
        final String id = Parameters.required(asked.id(), "id");
        return written(
                access,
                () -> {
                    writer.removeDeployKey(access, repository, id);
                    return new RemoveDeployKeyAnswer();
                });
    }

    @Override
    public CreateRepositoryAnswer createRepository(final Call<CreateRepositoryRequest> call) {
        final CreateRepositoryRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String organization = Parameters.required(asked.organization(), "organization");
        final String name = Parameters.required(asked.name(), "name");
        final RepositoryCreated created =
                written(
                        access,
                        () ->
                                writer.createRepository(
                                        access, organization, name, asked.private_()));
        return new CreateRepositoryAnswer(Dispatch.https(created.url()), created.created());
    }

    private static <T> T written(final ForgeAccess access, final Supplier<T> call) {
        return Dispatch.answering(access.token(), AdminAnswers::refusal, call);
    }

    /** A read cannot have an unknown outcome: one that says so is the adapter's failure. */
    private static @Nullable ContractException readRefusal(final RuntimeException failure) {
        return failure instanceof ForgeAdminRefused refused
                        && refused.reason() == ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN
                ? new Failed("The adapter answered a read with WriteOutcomeUnknown")
                : refusal(failure);
    }

    private static @Nullable ContractException refusal(final RuntimeException failure) {
        if (!(failure instanceof ForgeAdminRefused refused)) {
            return null;
        }
        return switch (refused.reason()) {
            case RATE_LIMITED -> new RateLimited(refused.retryAfterSeconds());
            case CREDENTIAL_REFUSED -> new CredentialRefused();
            case NO_SUCH_ORGANIZATION -> new NoSuchOrganization();
            case NO_SUCH_REPOSITORY -> new NoSuchRepository();
            case UNREACHABLE -> new Unreachable();
            case WRITE_OUTCOME_UNKNOWN -> new WriteOutcomeUnknown();
        };
    }
}
