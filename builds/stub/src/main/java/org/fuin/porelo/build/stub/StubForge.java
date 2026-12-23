package org.fuin.porelo.build.stub;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.build.api.Repository;
import org.fuin.porelo.build.api.RepositoryPage;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What the stub answers to the directory and the administration contracts, from the same answers
 * file as its other services and read again on every call.
 *
 * <p>The directory's answers are under {@code directory}, none of them found is the contract's
 * refusal for it:
 *
 * <pre>
 * {"directory": {
 *    "profiles": {"alice": {"login": "alice", "name": "Alice", "email": "alice@example.org"}},
 *    "keys": {"alice": {"authentication": ["ssh-ed25519 AAAA..."], "signing": ["ssh-ed25519 AAAA..."]}},
 *    "roles": {"acme": {"alice": "owner", "*": "member"}},
 *    "reach": [{"need": "members", "permission": "read:org", "state": "ready"}],
 *    "repositories": {"acme": [{"name": "app", "originalUrl": "https://forge.example/acme/app"}]},
 *    "reachable": [{"fullName": "acme/app", "https": "https://forge.example/acme/app", "ssh": "git@forge.example:acme/app.git",
 *                   "defaultBranch": "main", "private": true, "push": true}],
 *    "reachableOf": {"<tokenKey>": [{"fullName": "other/app", "https": "https://forge.example/other/app", "private": true}]},
 *    "reachablePage": 50,
 *    "revisions": {"https://forge.example/acme/app": "4f2a...", "https://forge.example/acme/empty": null},
 *    "hostKeys": {"https://forge.example/": ["ssh-ed25519 AAAA..."]},
 *    "installation": true},
 *  "directoryRefuse": {"reason": "RATE_LIMITED", "retryAfter": 30},
 *  "deployKeys": {"https://forge.example/acme/app": [{"id": "7", "title": "t", "key": "ssh-ed25519 AAAA...", "readOnly": true}]},
 *  "adminRefuse": {"reason": "UNREACHABLE"},
 *  "writeOutcomeUnknown": "applied"}
 * </pre>
 *
 * {@code reachable} is cut into pages of {@code reachablePage} rows, 50 unless named, and searched
 * page by page as a forge's adapter does, so a page may hold none and still name the next one.
 * {@code reachableOf} takes its place where tokens reach different repositories: each token by
 * {@link StubReader#tokenKey}, and one it does not name is refused. A login, organization or
 * repository the answers do not name is {@code NoSuchAccount}, {@code NoSuchOrganization} or {@code
 * NoSuchRepository}; an instance {@code hostKeys} does not name publishes none; a {@code signing}
 * list that is absent is a function left out, {@code keys:signing}. A {@code token} in the answers
 * is the only one accepted. Each write to the deploy keys is one line, never the token, in {@link
 * #WRITES} beside the answers and the keys read afterwards show it, so a test counts the writes
 * that were sent. {@code writeOutcomeUnknown} names {@code applied} or {@code lost}: the write is
 * then recorded as made or not and answered {@code WriteOutcomeUnknown}.
 */
final class StubForge {

    /** The file beside the answers each write to the deploy keys is recorded in. */
    static final String WRITES = "deploy-key-writes.jsonl";

    /** The directory functions the stub serves unless its answers leave some out. */
    static final List<String> DIRECTORY_FUNCTIONS =
            List.of(
                    "profile",
                    "keys",
                    "membership",
                    "reach",
                    "repositories",
                    "installation",
                    "revision",
                    "reachable",
                    "host-keys");

    /** The administration functions the stub serves unless its answers leave some out. */
    static final List<String> ADMIN_FUNCTIONS = List.of("deploy-keys");

    private final Path answers;

    StubForge(final Path answers) {
        this.answers = answers;
    }

    PersonProfile profile(final OptionalAccess access, final String login) {
        final Map<?, ?> directory = directory(access.token());
        if (!(map(directory.get("profiles")).get(login) instanceof Map<?, ?> profile)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT);
        }
        return new PersonProfile(
                text(profile.get("login")),
                nullable(profile.get("name")),
                nullable(profile.get("email")));
    }

    List<String> keys(
            final OptionalAccess access, final String login, final DirectoryReader.KeyKind kind) {
        final Map<?, ?> directory = directory(access.token());
        if (!(map(directory.get("keys")).get(login) instanceof Map<?, ?> kinds)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_ACCOUNT);
        }
        if (!(kinds.get(kind.wire()) instanceof List<?> keys)) {
            throw new FunctionNotSupported("keys:" + kind.wire());
        }
        return keys.stream().map(StubForge::text).toList();
    }

    /** The host keys the answers publish for an instance, asked without a token. */
    List<String> hostKeys(final String api) {
        final Map<?, ?> directory = directory(null);
        return map(directory.get("hostKeys")).get(api) instanceof List<?> keys
                ? keys.stream().map(StubForge::text).toList()
                : List.of();
    }

    DirectoryReader.Role membership(
            final ForgeAccess access, final String organization, final @Nullable String login) {
        final Map<?, ?> directory = directory(access.token());
        if (!(map(directory.get("roles")).get(organization) instanceof Map<?, ?> members)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_ORGANIZATION);
        }
        final Object role = members.get(login == null ? "*" : login);
        for (final DirectoryReader.Role each : DirectoryReader.Role.values()) {
            if (each.wire().equals(role)) {
                return each;
            }
        }
        return DirectoryReader.Role.NONE;
    }

    List<TokenReach> reach(
            final ForgeAccess access, final String organization, final String repository) {
        final Map<?, ?> directory = directory(access.token());
        final List<TokenReach> reach = new ArrayList<>();
        if (directory.get("reach") instanceof List<?> listed) {
            for (final Object each : listed) {
                final Map<?, ?> row = map(each);
                reach.add(
                        new TokenReach(
                                TokenReach.Need.valueOf(
                                        text(row.get("need")).toUpperCase(java.util.Locale.ROOT)),
                                text(row.get("permission")),
                                TokenReach.State.valueOf(
                                        text(row.get("state"))
                                                .toUpperCase(java.util.Locale.ROOT))));
            }
            return reach;
        }
        for (final TokenReach.Need need : TokenReach.Need.values()) {
            reach.add(new TokenReach(need, need.wire(), TokenReach.State.READY));
        }
        return reach;
    }

    RepositoryPage repositories(
            final ForgeAccess access, final String organization, final @Nullable String cursor) {
        final Map<?, ?> directory = directory(access.token());
        if (!(map(directory.get("repositories")).get(organization) instanceof List<?> rows)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_ORGANIZATION);
        }
        final List<Repository> repositories = new ArrayList<>();
        for (final Object row : rows) {
            final Map<?, ?> fields = map(row);
            repositories.add(
                    new Repository(text(fields.get("name")), nullable(fields.get("originalUrl"))));
        }
        return new RepositoryPage(repositories, null);
    }

    ReachablePage reachable(
            final ForgeAccess access,
            final @Nullable String search,
            final @Nullable String cursor) {
        final Map<?, ?> directory = directory(access.token());
        final List<?> rows = reached(directory, access.token());
        final int size =
                directory.get("reachablePage") instanceof Number number ? number.intValue() : 50;
        if (size < 1) {
            throw new IllegalArgumentException("reachablePage must be at least 1");
        }
        final int from = cursor == null ? 0 : start(cursor, rows.size());
        final int to = Math.min(rows.size(), from + size);
        final List<ReachableRepository> repositories = new ArrayList<>();
        for (final Object row : rows.subList(from, to)) {
            final Map<?, ?> fields = map(row);
            final String fullName = text(fields.get("fullName"));
            if (search == null
                    || fullName.toLowerCase(java.util.Locale.ROOT)
                            .contains(search.toLowerCase(java.util.Locale.ROOT))) {
                repositories.add(
                        new ReachableRepository(
                                fullName,
                                text(fields.get("https")),
                                nullable(fields.get("ssh")),
                                nullable(fields.get("defaultBranch")),
                                Boolean.TRUE.equals(fields.get("private")),
                                fields.get("push") instanceof Boolean push ? push : null));
            }
        }
        return new ReachablePage(repositories, to < rows.size() ? String.valueOf(to) : null);
    }

    private static List<?> reached(final Map<?, ?> directory, final String token) {
        if (directory.get("reachableOf") instanceof Map<?, ?> each) {
            if (each.get(StubReader.tokenKey(token)) instanceof List<?> listed) {
                return listed;
            }
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.CREDENTIAL_REFUSED);
        }
        return directory.get("reachable") instanceof List<?> listed ? listed : List.of();
    }

    private static int start(final String cursor, final int rows) {
        if (!cursor.matches("[1-9][0-9]{0,5}") || Integer.parseInt(cursor) >= rows) {
            throw new IllegalArgumentException("The cursor is none this listing gave");
        }
        return Integer.parseInt(cursor);
    }

    boolean installation(final ForgeAccess access) {
        return Boolean.TRUE.equals(directory(access.token()).get("installation"));
    }

    @Nullable String revision(final ForgeAccess access, final String repository) {
        final Map<?, ?> revisions = map(directory(access.token()).get("revisions"));
        if (!revisions.containsKey(repository)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.NO_SUCH_REPOSITORY);
        }
        return nullable(revisions.get(repository));
    }

    List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
        final Map<?, ?> all = admin(access.token());
        final Map<String, DeployKey> keys = new LinkedHashMap<>();
        if (map(all.get("deployKeys")).get(repository) instanceof List<?> rows) {
            for (final Object row : rows) {
                final Map<?, ?> fields = map(row);
                keys.put(
                        text(fields.get("id")),
                        new DeployKey(
                                text(fields.get("id")),
                                text(fields.get("title")),
                                text(fields.get("key")),
                                Boolean.TRUE.equals(fields.get("readOnly"))));
            }
        }
        for (final Map<?, ?> write : writes()) {
            if (!repository.equals(write.get("repository"))
                    || write.get("applied") == Boolean.FALSE) {
                continue;
            }
            if ("add".equals(write.get("op"))) {
                keys.put(
                        text(write.get("id")),
                        new DeployKey(
                                text(write.get("id")),
                                text(write.get("title")),
                                text(write.get("key")),
                                Boolean.TRUE.equals(write.get("readOnly"))));
            } else {
                keys.remove(text(write.get("id")));
            }
        }
        return List.copyOf(keys.values());
    }

    DeployKeyAdded addDeployKey(
            final ForgeAccess access,
            final String repository,
            final String title,
            final String key,
            final boolean readOnly) {
        final Map<?, ?> all = admin(access.token());
        for (final DeployKey each : deployKeys(access, repository)) {
            if (each.key().equals(key)) {
                return new DeployKeyAdded(each.id(), false);
            }
        }
        final String id = String.valueOf(100 + writes().size());
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("op", "add");
        line.put("repository", repository);
        line.put("id", id);
        line.put("title", title);
        line.put("key", key);
        line.put("readOnly", Boolean.valueOf(readOnly));
        record(line, all);
        return new DeployKeyAdded(id, true);
    }

    void removeDeployKey(final ForgeAccess access, final String repository, final String id) {
        final Map<?, ?> all = admin(access.token());
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("op", "remove");
        line.put("repository", repository);
        line.put("id", id);
        record(line, all);
    }

    /** Writes one line, and answers an unknown outcome when the answers say so. */
    private void record(final Map<String, Object> line, final Map<?, ?> all) {
        final String unknown = nullable(all.get("writeOutcomeUnknown"));
        if (unknown != null) {
            line.put("applied", Boolean.valueOf("applied".equals(unknown)));
        }
        try {
            Files.writeString(
                    answers.resolveSibling(WRITES),
                    Json.write(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
        }
        if (unknown != null) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
    }

    private List<Map<?, ?>> writes() {
        final Path file = answers.resolveSibling(WRITES);
        if (!Files.exists(file)) {
            return List.of();
        }
        final List<Map<?, ?>> lines = new ArrayList<>();
        try {
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank() && Json.parseExact(line) instanceof Map<?, ?> write) {
                    lines.add(write);
                }
            }
        } catch (IOException ex) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
        }
        return lines;
    }

    private Map<?, ?> directory(final @Nullable String token) {
        final Map<?, ?> all = all();
        if (all.get("directoryRefuse") instanceof Map<?, ?> refuse) {
            final ForgeDirectoryRefused.Reason reason =
                    ForgeDirectoryRefused.Reason.valueOf(text(refuse.get("reason")));
            throw reason == ForgeDirectoryRefused.Reason.RATE_LIMITED
                    ? ForgeDirectoryRefused.rateLimited(
                            refuse.get("retryAfter") instanceof Number number
                                    ? number.longValue()
                                    : 0)
                    : new ForgeDirectoryRefused(reason);
        }
        if (all.get("token") != null && token != null && !text(all.get("token")).equals(token)) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.CREDENTIAL_REFUSED);
        }
        return map(all.get("directory"));
    }

    private Map<?, ?> admin(final String token) {
        final Map<?, ?> all = all();
        if (all.get("adminRefuse") instanceof Map<?, ?> refuse) {
            final ForgeAdminRefused.Reason reason =
                    ForgeAdminRefused.Reason.valueOf(text(refuse.get("reason")));
            throw reason == ForgeAdminRefused.Reason.RATE_LIMITED
                    ? ForgeAdminRefused.rateLimited(
                            refuse.get("retryAfter") instanceof Number number
                                    ? number.longValue()
                                    : 0)
                    : new ForgeAdminRefused(reason);
        }
        if (all.get("token") != null && !text(all.get("token")).equals(token)) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.CREDENTIAL_REFUSED);
        }
        return all;
    }

    private Map<?, ?> all() {
        try {
            return map(Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8)));
        } catch (IOException ex) {
            throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.UNREACHABLE);
        }
    }

    private static Map<?, ?> map(final @Nullable Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static @Nullable String nullable(final @Nullable Object value) {
        return value instanceof String text ? text : null;
    }
}
