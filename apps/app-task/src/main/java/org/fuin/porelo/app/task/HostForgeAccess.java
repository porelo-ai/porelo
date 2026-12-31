package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.HostForgeLending;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.FirstAnswer;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.access.FetchAccess;
import org.jspecify.annotations.Nullable;

/**
 * What a fetch through a host's own gate uses: a forge token the host's helper makes for this
 * person, for that fetch alone. The gate answers no one without one, and no vault holds it.
 *
 * <p><strong>Only the root-owned host file's {@code fetch_from}, on this machine's loopback, and
 * only where root's {@code forge.conf} names the host's forge.</strong> A machine without that file
 * asks nothing, whether the host program is there or not. Any other address, a project's own or a
 * redirect's, gets what the caller lends otherwise. The token goes to git in its environment, with
 * redirects off; what the helper or git says never goes into a word of a refusal, because either
 * can hold it.
 */
final class HostForgeAccess implements FetchAccess {

    private static final Pattern GATE =
            Pattern.compile("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/[^\\s@?#]*");

    private static final Pattern ONE_TOKEN = Pattern.compile("\\S+");

    private final PoreloContext context;

    private final @Nullable String fetchFrom;

    private final FetchAccess otherwise;
    private final java.util.function.BooleanSupplier installed;
    private final java.util.function.BooleanSupplier forge;

    private final org.fuin.porelo.core.feature.FeatureLocks features;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param fetchFrom The host file's {@code fetch_from}, or {@code null} when it names none.
     * @param otherwise What any other address is lent.
     */
    HostForgeAccess(
            final PoreloContext context,
            final @Nullable String fetchFrom,
            final FetchAccess otherwise) {
        this(
                context,
                fetchFrom,
                otherwise,
                () -> java.nio.file.Files.isRegularFile(context.paths().hostProgram()),
                () ->
                        HostForgeSettings.read(
                                        context.paths().hostDirectory().resolve("forge.conf"),
                                        HostCentral.ATTRIBUTES)
                                != null);
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param fetchFrom The host file's {@code fetch_from}, or {@code null} when it names none.
     * @param otherwise What any other address is lent.
     * @param installed Whether the host program is there, said when it is asked and is not.
     * @param forge Whether root's {@code forge.conf} names a forge on this machine: without it,
     *     nothing is asked of the host program, whether it is there or not.
     */
    HostForgeAccess(
            final PoreloContext context,
            final @Nullable String fetchFrom,
            final FetchAccess otherwise,
            final java.util.function.BooleanSupplier installed,
            final java.util.function.BooleanSupplier forge) {
        this(context, fetchFrom, otherwise, installed, forge, null);
    }

    /**
     * Constructor, for a test that names where the feature locks lie.
     *
     * @param context The machine.
     * @param fetchFrom The host file's {@code fetch_from}, or {@code null} when it names none.
     * @param otherwise What any other address is lent.
     * @param installed Whether the host program is there.
     * @param forge Whether root's {@code forge.conf} names a forge on this machine.
     * @param features The feature locks, or {@code null} for the machine's own.
     */
    HostForgeAccess(
            final PoreloContext context,
            final @Nullable String fetchFrom,
            final FetchAccess otherwise,
            final java.util.function.BooleanSupplier installed,
            final java.util.function.BooleanSupplier forge,
            final org.fuin.porelo.core.feature.@Nullable FeatureLocks features) {
        this.context = context;
        this.fetchFrom = fetchFrom;
        this.otherwise = otherwise;
        this.installed = installed;
        this.forge = forge;
        this.features =
                features == null ? org.fuin.porelo.core.feature.FeatureLocks.system() : features;
    }

    /**
     * Tells whether a fetch of this address asks the host's helper for a token.
     *
     * @param address The address.
     * @return Whether it does.
     */
    boolean asksFor(final String address) {
        return address.equals(fetchFrom) && GATE.matcher(address).matches() && forge.getAsBoolean();
    }

    /**
     * The forge's own root, {@code http://127.0.0.1:<port>/}, of an address {@link #GATE} takes.
     */
    private static String forge(final String address) {
        return address.substring(0, address.indexOf('/', "http://".length()) + 1);
    }

    @Override
    public java.time.Duration firstAnswer() {
        return FirstAnswer.limit(context.limits());
    }

    @Override
    public Lease lend(final String address) {
        if (!asksFor(address)) {
            return otherwise.lend(address);
        }
        // Asked before the forge is held: an adapter that cannot say it leaves no lock behind.
        final String user;
        try {
            user =
                    HostForgeSettings.tokenUser(
                            context, context.paths().hostDirectory().resolve("forge.conf"));
        } catch (final CredentialRefusal ex) {
            throw new Denied(
                    69, OrganizationQuestions.Refused.CANNOT_SAY, String.valueOf(ex.getMessage()));
        }
        // Held while the fetch has its token, with no record: a removal of the forge waits for no
        // fetch, and none starts while the forge is being taken out.
        final AutoCloseable held;
        try {
            held = HostForgeLending.forgeHeld(features);
        } catch (final HostForgeLending.ForgeRefused ex) {
            throw new Denied(
                    ex.code(),
                    OrganizationQuestions.Refused.CANNOT_SAY,
                    String.valueOf(ex.getMessage()));
        }
        final ForgeToken token;
        try {
            token = new ForgeToken(user, token());
        } catch (final RuntimeException ex) {
            letGo(held);
            throw ex;
        }
        final String header = token.header();
        return new Lease() {
            @Override
            public Map<String, String> environment() {
                return Map.of(
                        "GIT_CONFIG_COUNT", "2",
                        // Named for this forge alone: git's settings can rewrite an address
                        // after it was checked here, and the header must not follow it.
                        "GIT_CONFIG_KEY_0", "http." + forge(address) + ".extraHeader",
                        "GIT_CONFIG_VALUE_0", header,
                        "GIT_CONFIG_KEY_1", "http.followRedirects",
                        "GIT_CONFIG_VALUE_1", "false",
                        "GIT_ALLOW_PROTOCOL", "http");
            }

            @Override
            public java.util.Set<String> lent() {
                return token.forms();
            }

            @Override
            public void close() {
                letGo(held);
            }
        };
    }

    /** Lets a held forge go; closing the descriptor lets the lock go whatever it says. */
    private static void letGo(final AutoCloseable held) {
        try {
            held.close();
        } catch (final Exception ex) {
            // The descriptor is closed: the kernel let the lock go.
        }
    }

    private String token() {
        final CommandResult asked;
        try {
            asked =
                    context.runner()
                            .run(
                                    // Lent for this command, beside the tokens a running task
                                    // holds.
                                    HostForgeLending.onHost(
                                                    context.paths().hostProgram(),
                                                    "forge",
                                                    "lend-token")
                                            .withInput(""));
        } catch (final CommandException ex) {
            requireInstalled();
            throw cannotSay();
        }
        if (asked.exitCode() == 65) {
            throw new Denied(
                    65,
                    OrganizationQuestions.Refused.REFUSED_STATE,
                    "the host refuses this person: locked or revoked");
        }
        final String out = asked.standardOutput();
        // One line end a helper may print after the token is no part of it.
        final String token = out.endsWith("\n") ? out.substring(0, out.length() - 1) : out;
        if (!asked.successful() || !ONE_TOKEN.matcher(token).matches()) {
            requireInstalled();
            throw cannotSay();
        }
        return token;
    }

    private void requireInstalled() {
        if (!installed.getAsBoolean()) {
            throw new Denied(
                    69,
                    OrganizationQuestions.Refused.CANNOT_SAY,
                    "the host's /usr/sbin/porelo-host is missing; install the porelo-host package");
        }
    }

    private static Denied cannotSay() {
        return new Denied(
                69,
                OrganizationQuestions.Refused.CANNOT_SAY,
                "the host's helper gave no token for its forge");
    }

    /** The host's helper gave no token: its words are not here, its output may hold one. */
    static final class Denied extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int code;

        private final String reason;

        Denied(final int code, final String reason, final String words) {
            super(words);
            this.code = code;
            this.reason = reason;
        }

        /**
         * Returns the exit code.
         *
         * @return It.
         */
        int code() {
            return code;
        }

        /**
         * Returns the contract's reason.
         *
         * @return It.
         */
        String reason() {
            return reason;
        }
    }
}
