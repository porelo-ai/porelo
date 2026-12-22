package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.adapter.build.BuildAnswer;
import org.fuin.porelo.contracts.adapter.build.BuildRequest;
import org.fuin.porelo.contracts.adapter.build.CredentialRefused;
import org.fuin.porelo.contracts.adapter.build.HeadAnswer;
import org.fuin.porelo.contracts.adapter.build.HeadRequest;
import org.fuin.porelo.contracts.adapter.build.NoSuchRepository;
import org.fuin.porelo.contracts.adapter.build.RateLimited;
import org.fuin.porelo.contracts.adapter.build.Unreachable;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/** Answers the build contract from an adapter's reader. */
final class BuildAnswers implements org.fuin.porelo.contracts.adapter.build.BuildServer {

    private static final String READ_LOG = ForgeContracts.BUILD.function("read-log").name();

    private final BuildReader reader;

    private final AdapterDescription description;

    /**
     * Constructor.
     *
     * @param reader What answers.
     * @param description The adapter's describe, which says whether logs are read.
     */
    BuildAnswers(final BuildReader reader, final AdapterDescription description) {
        this.reader = reader;
        this.description = description;
    }

    @Override
    public HeadAnswer head(final Call<HeadRequest> call) {
        final HeadRequest asked = call.request();
        final String branch = Parameters.required(asked.branch(), "branch");
        final Target target = target(asked.upstream(), asked.api(), asked.token());
        return new HeadAnswer(
                Dispatch.answering(
                        target.token(), BuildAnswers::refusal, () -> reader.head(target, branch)));
    }

    @Override
    public BuildAnswer build(final Call<BuildRequest> call) {
        final BuildRequest asked = call.request();
        final String commit = Parameters.required(asked.commit(), "commit");
        final Build.Logs logs = logs(asked.logs());
        if (logs != Build.Logs.NONE) {
            description.requireServes(ForgeContracts.BUILD.service(), READ_LOG);
        }
        final Target target = target(asked.upstream(), asked.api(), asked.token());
        return ForgeMapper.build(
                Dispatch.answering(
                        target.token(),
                        BuildAnswers::refusal,
                        () -> reader.build(target, commit, logs)));
    }

    private static Target target(final String upstream, final String api, final String token) {
        return new Target(
                Parameters.required(upstream, "upstream"),
                api,
                Parameters.required(token, "token"));
    }

    /** Absent, it is "failure": a caller that does not say wants the failed jobs' logs. */
    private static Build.Logs logs(final @Nullable String name) {
        try {
            return name == null ? Build.Logs.FAILURE : Build.Logs.of(name);
        } catch (IllegalArgumentException ex) {
            throw new InvalidParameter("logs");
        }
    }

    private static @Nullable ContractException refusal(final RuntimeException failure) {
        if (!(failure instanceof BuildRefused refused)) {
            return null;
        }
        final String detail = refused.detail();
        final long retryAfter = refused.retryAfterSeconds();
        return switch (refused.reason()) {
            case RATE_LIMITED -> new RateLimited(detail, retryAfter);
            case CREDENTIAL_REFUSED -> new CredentialRefused(detail, retryAfter);
            case NO_SUCH_REPOSITORY -> new NoSuchRepository(detail, retryAfter);
            case UNREACHABLE -> new Unreachable(detail, retryAfter);
        };
    }
}
