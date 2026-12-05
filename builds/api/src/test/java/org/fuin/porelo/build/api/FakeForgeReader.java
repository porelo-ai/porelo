package org.fuin.porelo.build.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * A forge adapter the tests start as an executable, serving the directory and the administration
 * contracts with fixed answers, so a test sees what crossed the socket.
 *
 * <p>The login {@code octo} has a profile and keys, {@code ghost} is no account, {@code nosigning}
 * lists no signing keys, {@code leak} fails with the token in its message. The token {@code wrong}
 * is refused. A repository ending in {@code /empty} has no revision, one ending in {@code /hidden}
 * cannot be read. The deploy keys of a repository start empty and keep what is written; a
 * repository containing {@code unknown-applied} or {@code unknown-lost} answers an unknown outcome
 * to every write, after making it or not. Every call is a line in the file {@link #LOG} names,
 * never with the token.
 */
public final class FakeForgeReader implements BuildReader, DirectoryReader, AdminWriter {

    /** The environment variable naming the file every call is written to. */
    static final String LOG = "FAKE_FORGE_LOG";

    private final FakeReader builds = new FakeReader();

    private final List<DeployKey> keys = new ArrayList<>();

    /**
     * Runs the fake as an adapter executable.
     *
     * @param arguments As every adapter takes them.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(new FakeForgeReader(), arguments);
    }

    @Override
    public AdapterDescription describe() {
        return AdapterDescription.of(
                "fake",
                List.of(),
                AdapterDescription.Service.of(
                        ForgeContracts.DIRECTORY,
                        List.of("token"),
                        "profile",
                        "keys",
                        "membership",
                        "reach",
                        "repositories",
                        "installation",
                        "revision"),
                AdapterDescription.Service.of(
                        ForgeContracts.ADMIN, List.of("token"), "deploy-keys"),
                builds.describe().service("build").orElseThrow());
    }

    @Override
    public String head(final Target target, final String branch) {
        return builds.head(target, branch);
    }

    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        return builds.build(target, commit, logs);
    }

    @Override
    public PersonProfile profile(final OptionalAccess access, final String login) {
        log("profile " + login + " " + (access.token() == null ? "none" : "lent"));
        refuse(access.token(), login);
        return new PersonProfile(login, "Octo", null);
    }

    @Override
    public List<String> keys(final OptionalAccess access, final String login, final KeyKind kind) {
        log("keys " + login + " " + kind.wire());
        refuse(access.token(), login);
        if (kind == KeyKind.SIGNING && login.equals("nosigning")) {
            throw new FunctionNotSupported("keys:signing");
        }
        return List.of("ssh-ed25519 AAAA" + kind.wire());
    }

    @Override
    public Role membership(
            final ForgeAccess access, final String organization, final @Nullable String login) {
        log("membership " + organization + " " + login);
        refuse(access.token(), "x");
        return login == null || login.equals("octo") ? Role.OWNER : Role.NONE;
    }

    @Override
    public List<TokenReach> reach(
            final ForgeAccess access, final String organization, final String repository) {
        log("reach " + organization + " " + repository);
        refuse(access.token(), "x");
        final List<TokenReach> reach = new ArrayList<>();
        for (final TokenReach.Need need : TokenReach.Need.values()) {
            reach.add(
                    new TokenReach(
                            need,
                            need.wire() + ":write",
                            need == TokenReach.Need.WORKFLOWS
                                    ? TokenReach.State.MISSING
                                    : TokenReach.State.READY));
        }
        return reach;
    }

    @Override
    public RepositoryPage repositories(
            final ForgeAccess access, final String organization, final @Nullable String cursor) {
        log("repositories " + organization + " " + cursor);
        refuse(access.token(), "x");
        return cursor == null
                ? new RepositoryPage(List.of(new Repository("one", null)), "next")
                : new RepositoryPage(
                        List.of(new Repository("two", "https://forge.example/o/two")), null);
    }

    @Override
    public boolean installation(final ForgeAccess access) {
        log("installation");
        return true;
    }

    @Override
    public @Nullable String revision(final ForgeAccess access, final String repository) {
        log("revision " + repository);
        refuse(access.token(), "x");
        if (repository.endsWith("/hidden")) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_REPOSITORY);
        }
        return repository.endsWith("/empty") ? null : "a".repeat(40);
    }

    @Override
    public List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
        log("deploy-keys list " + repository);
        refuseAdmin(access.token());
        return List.copyOf(keys);
    }

    @Override
    public DeployKeyAdded addDeployKey(
            final ForgeAccess access,
            final String repository,
            final String title,
            final String key,
            final boolean readOnly) {
        log("deploy-keys add " + repository + " " + title + " readOnly=" + readOnly);
        refuseAdmin(access.token());
        final String id = Integer.toString(keys.size() + 1);
        if (!repository.contains("unknown-lost")) {
            keys.add(new DeployKey(id, title, key, readOnly));
        }
        if (repository.contains("unknown")) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
        return new DeployKeyAdded(id, true);
    }

    @Override
    public void removeDeployKey(
            final ForgeAccess access, final String repository, final String id) {
        log("deploy-keys remove " + repository + " " + id);
        refuseAdmin(access.token());
        keys.removeIf(each -> each.id().equals(id));
        if (repository.contains("unknown")) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
    }

    private static void refuse(final @Nullable String token, final String login) {
        if ("wrong".equals(token)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.CREDENTIAL_REFUSED);
        }
        if (login.equals("ghost")) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT);
        }
        if (login.equals("leak")) {
            throw new IllegalStateException("the forge said " + token + " is no good");
        }
    }

    private static void refuseAdmin(final String token) {
        if ("wrong".equals(token)) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.CREDENTIAL_REFUSED);
        }
    }

    private static void log(final String line) {
        final String file = System.getenv(LOG);
        if (file == null) {
            return;
        }
        try {
            Files.writeString(
                    Path.of(file),
                    line + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
