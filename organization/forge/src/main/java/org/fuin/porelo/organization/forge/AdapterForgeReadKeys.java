package org.fuin.porelo.organization.forge;

import java.net.URI;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.ForgeReadKeys;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * A host's read-only deploy key on one repository, kept through an installed forge adapter.
 *
 * <p>A key is added only read-only: the flag is fixed here, no caller gives it. Only a key the
 * adapter lists read-only under the host's own title is removed as the host's. A change whose
 * outcome the adapter did not say is sent once, and then the keys are read once to see what is
 * there: it is never sent again blindly.
 */
public final class AdapterForgeReadKeys implements ForgeReadKeys {

    private static final String NAME = "[A-Za-z0-9][A-Za-z0-9._-]{0,99}";

    private static final Pattern REPOSITORY =
            Pattern.compile(
                    "(?:git@[^:/]+:|ssh://git@[^/]+/)([A-Za-z0-9][A-Za-z0-9._-]{0,99})"
                            + "/([A-Za-z0-9][A-Za-z0-9._-]{0,99}?)(?:\\.git)?/?");

    private static final String UNKNOWN =
            "the forge did not say whether the change was made; read the keys again before"
                    + " retrying";

    private static final String WRITE_ACCESS =
            "the repository holds this key with write access; remove it there";

    private static final String ABSENT =
            "the forge said this key was there already but does not list it; read the keys again"
                    + " before retrying";

    private static final String WAIT = "the forge asks to wait; try again later";

    private final ForgeAdapter adapter;

    private final ForgeAccess access;

    private final String repository;

    private AdapterForgeReadKeys(
            final ForgeAdapter adapter,
            final URI forge,
            final String token,
            final String owner,
            final String name) {
        this.adapter = adapter;
        this.access = new ForgeAccess(forge.toString(), token);
        this.repository = forge + "/" + owner + "/" + name;
    }

    /**
     * Prepares to ask a forge about the repository an ssh address names.
     *
     * @param adapter The installed adapter for the forge.
     * @param address The repository's ssh address.
     * @param token The token, lent to the adapter for each call.
     * @return The repository's read keys.
     * @throws IllegalArgumentException When the address is none; the message never holds the token.
     */
    public static AdapterForgeReadKeys ofAddress(
            final ForgeAdapter adapter, final String address, final String token) {
        final Matcher matcher = REPOSITORY.matcher(address);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("no repository's ssh address");
        }
        return new AdapterForgeReadKeys(
                adapter,
                ForgeAddress.of(address).forge(),
                token,
                matcher.group(1),
                matcher.group(2));
    }

    /**
     * Prepares to ask a forge about one repository named by its owner and name.
     *
     * @param adapter The installed adapter for the forge.
     * @param forge The forge's address.
     * @param owner The repository's owner.
     * @param name The repository's name, without {@code .git}.
     * @param token The token, lent to the adapter for each call.
     * @return The repository's read keys.
     * @throws IllegalArgumentException When a name is none a forge takes; the message never holds
     *     the token.
     */
    public static AdapterForgeReadKeys of(
            final ForgeAdapter adapter,
            final URI forge,
            final String owner,
            final String name,
            final String token) {
        if (!owner.matches(NAME) || !name.matches(NAME) || name.endsWith(".git")) {
            throw new IllegalArgumentException("no repository's owner and name");
        }
        return new AdapterForgeReadKeys(adapter, forge, token, owner, name);
    }

    @Override
    public boolean add(final String key, final String title) {
        return changing(
                writer -> {
                    for (final DeployKey held : list(writer)) {
                        if (same(held.key(), key)) {
                            if (held.readOnly()) {
                                return false;
                            }
                            throw new Refused(Refused.NOT_ALLOWED, WRITE_ACCESS, null);
                        }
                    }
                    try {
                        if (writer.addDeployKey(access, repository, title, key, true).added()) {
                            return true;
                        }
                        // "Already there" is the adapter's word, not a fact about the key: the list
                        // says whether what is there only reads.
                        return alreadyThere(writer, key);
                    } catch (ForgeAdminRefused refused) {
                        if (refused.reason() != ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN) {
                            throw refused;
                        }
                        // Sent once; what is there now says whether it was made.
                        for (final DeployKey held : list(writer)) {
                            if (same(held.key(), key) && held.readOnly()) {
                                return true;
                            }
                        }
                        throw new Refused(Refused.CANNOT_SAY, UNKNOWN, null);
                    }
                });
    }

    /** Checks a key the adapter says was there already: false when it is, and only reads. */
    private boolean alreadyThere(final InstalledAdminWriter writer, final String key) {
        final @Nullable DeployKey held = find(list(writer), key);
        if (held == null) {
            throw new Refused(Refused.CANNOT_SAY, ABSENT, null);
        }
        if (!held.readOnly()) {
            throw new Refused(Refused.NOT_ALLOWED, WRITE_ACCESS, null);
        }
        return false;
    }

    @Override
    public boolean remove(final String key) {
        return changing(
                writer -> {
                    final @Nullable DeployKey held = find(list(writer), key);
                    return held != null && removed(writer, held, key);
                });
    }

    @Override
    public boolean removeHosts(final String key, final String title) {
        return changing(
                writer -> {
                    final @Nullable DeployKey held = find(list(writer), key);
                    if (held == null) {
                        return false;
                    }
                    if (!title.equals(held.title()) || !held.readOnly()) {
                        throw new Refused(
                                Refused.NOT_ALLOWED,
                                "the repository holds this key under another title or with write"
                                        + " access; it is left as it is",
                                null);
                    }
                    return removed(writer, held, key);
                });
    }

    @Override
    public @Nullable String revision() {
        try {
            return adapter.directory(reader -> reader.revision(access, repository));
        } catch (RuntimeException ex) {
            // A commit the forge will not name is no failure of changing its read key.
            return null;
        }
    }

    /** Removes one listed key once; an unknown outcome is settled by one read of the list. */
    private boolean removed(
            final InstalledAdminWriter writer, final DeployKey held, final String key) {
        try {
            writer.removeDeployKey(access, repository, held.id());
            return true;
        } catch (ForgeAdminRefused refused) {
            if (refused.reason() != ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN) {
                throw refused;
            }
            if (find(list(writer), key) == null) {
                return true;
            }
            throw new Refused(Refused.CANNOT_SAY, UNKNOWN, null);
        }
    }

    private static @Nullable DeployKey find(final List<DeployKey> keys, final String key) {
        for (final DeployKey held : keys) {
            if (same(held.key(), key)) {
                return held;
            }
        }
        return null;
    }

    private List<DeployKey> list(final InstalledAdminWriter writer) {
        return writer.deployKeys(access, repository);
    }

    /**
     * Runs one change on one started adapter, with the adapter's refusals as the organization's.
     */
    private boolean changing(
            final java.util.function.Function<InstalledAdminWriter, Boolean> change) {
        if (!ReviewAddress.isLendable(access.api())) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "no token is lent to the forge's address; nothing was asked of it",
                    null);
        }
        try {
            return adapter.admin(change);
        } catch (ForgeAdminRefused refused) {
            throw refusal(refused);
        } catch (FunctionNotSupported ex) {
            throw new Refused(
                    Refused.CANNOT_SAY, "the forge's adapter does not keep deploy keys", null);
        } catch (BuildReaderException ex) {
            throw new Refused(Refused.CANNOT_SAY, "the forge's adapter failed", null);
        } catch (LendingRefused ex) {
            final Refused refused =
                    new Refused(Refused.CANNOT_SAY, String.valueOf(ex.getMessage()), null);
            refused.initCause(ex);
            throw refused;
        }
    }

    private static Refused refusal(final ForgeAdminRefused refused) {
        return switch (refused.reason()) {
            case CREDENTIAL_REFUSED, NO_SUCH_REPOSITORY, NO_SUCH_ORGANIZATION ->
                    new Refused(
                            Refused.NOT_ALLOWED,
                            "the forge refuses this token for the repository",
                            null);
            case UNREACHABLE ->
                    new Refused(Refused.CANNOT_SAY, "the forge cannot be reached", null);
            case RATE_LIMITED -> new Refused(Refused.CANNOT_SAY, WAIT, null);
            case WRITE_OUTCOME_UNKNOWN -> new Refused(Refused.CANNOT_SAY, UNKNOWN, null);
        };
    }

    private static boolean same(final String held, final String key) {
        final String[] one = held.strip().split("\\s+");
        final String[] other = key.strip().split("\\s+");
        return one.length >= 2
                && other.length >= 2
                && one[0].equals(other[0])
                && one[1].equals(other[1]);
    }
}
