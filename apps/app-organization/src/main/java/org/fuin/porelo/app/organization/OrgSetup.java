package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationException;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.vault.AgentKey;
import org.fuin.porelo.vault.SshAgentClient;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;

/** Points this machine at an organization, once it is seen to answer. */
public final class OrgSetup {

    @Option(
            names = "--organization",
            paramLabel = "ADDRESS",
            description = "Points this machine at the organization kept at this address.")
    private @Nullable String address;

    @Option(
            names = "--organization-checkout",
            paramLabel = "PATH",
            description =
                    "Names the checkout you keep of the organization's repository, which signing a"
                            + " repository's file reads where it stands.")
    private @Nullable Path organizationCheckout;

    @Option(
            names = "--project-checkout",
            paramLabel = "PROJECT=PATH",
            description =
                    "Names the checkout you keep of a project's repository; may be given more than"
                            + " once.")
    private Map<String, Path> projectCheckouts = new LinkedHashMap<>();

    @Option(names = "--replace", description = "Replaces the organization this machine has.")
    private boolean replace;

    @Option(
            names = "--forge-adapter",
            paramLabel = "NAME",
            description =
                    "Names the installed adapter of the organization's forge, where several fit its"
                            + " address.")
    private @Nullable String forgeAdapter;

    @Option(
            names = "--json",
            description =
                    "Answers an organization's set-up as JSON; with --uninstall, says what blocks"
                            + " taking Porelo off this account and what is lost, and changes nothing.")
    private boolean json;

    @Mixin final GivenToken given = new GivenToken();

    /** What {@link #configure} answers for a read that waits for a token a person offered. */
    private static final int TOKEN_MISSING = -1;

    /** The organization this set-up reads, whose forge may wait for a token. */
    private @Nullable OrganizationForge reading;

    /** Replaced by a test, which has no forge to ask. */
    OrgAccess.Opener opener = OrgAccess.REAL;

    /**
     * Returns whether this set-up is the organization's, and not the account's.
     *
     * @return Whether an address, its forge's adapter or a checkout was named.
     */
    public boolean named() {
        return address != null
                || forgeAdapter != null
                || given.named()
                || organizationCheckout != null
                || !projectCheckouts.isEmpty();
    }

    /**
     * Returns whether the answer is one for a program.
     *
     * @return Whether {@code --json} was given.
     */
    public boolean json() {
        return json;
    }

    /**
     * Checks the organization and writes this machine's settings.
     *
     * @param machine The machine.
     * @param spec The command, whose streams it answers on.
     * @return The exit code.
     * @throws IOException When something unexpected happened.
     */
    public int run(final AccountContext machine, final CommandSpec spec) throws IOException {
        try {
            given.check(address != null, "--organization");
            final int code =
                    FileLocks.holding(
                            OrganizationForge.settingsLock(machine),
                            () -> configure(machine, spec));
            if (code != TOKEN_MISSING) {
                return code;
            }
            // Asked only now, with nothing held: most reads need no token.
            given.read(machine, java.util.Objects.requireNonNull(reading, "a read waited"));
        } catch (Refused refused) {
            return OrgOutput.refuse(spec, json, refused);
        }
        return FileLocks.holding(
                OrganizationForge.settingsLock(machine), () -> configure(machine, spec));
    }

    private int configure(final AccountContext machine, final CommandSpec spec) throws IOException {
        try {
            if (OrgDeparture.read(machine) != null) {
                throw new Refused(
                        Refused.EXISTS,
                        "a leave is unfinished: run porelo org leave again before setup",
                        null);
            }
            if (address == null && forgeAdapter != null) {
                throw new Refused(Refused.USAGE, "--forge-adapter goes with --organization", null);
            }
            final Map<String, @Nullable Object> answer =
                    address == null ? new LinkedHashMap<>() : answer(machine, spec);
            final Map<String, String> checkouts = checkouts(machine);
            if (address == null) {
                if (json) {
                    answer.put("checkouts", checkouts);
                    OrgOutput.answer(spec, answer);
                } else {
                    checkouts.forEach(
                            (what, where) ->
                                    OrgOutput.line(spec, "Checkout of " + what + ": " + where));
                }
                return 0;
            }
            if (!checkouts.isEmpty()) {
                answer.put("checkouts", checkouts);
            }
            if (json) {
                OrgOutput.answer(spec, answer);
            } else {
                OrgOutput.line(spec, "This machine's organization: " + answer.get("name"));
                if (answer.get("login") == null) {
                    OrgOutput.line(
                            spec,
                            "No key in your agent has a card there: this machine only reads.");
                    OrgOutput.line(
                            spec,
                            "If you have a card, open the KeePassXC database that holds its key,"
                                    + " then run this again.");
                } else {
                    OrgOutput.line(spec, "Acting here as " + answer.get("login"));
                }
                checkouts.forEach(
                        (what, where) ->
                                OrgOutput.line(spec, "Checkout of " + what + ": " + where));
            }
            return 0;
        } catch (Refused refused) {
            if (Refused.FORGE_TOKEN_NEEDED.equals(refused.reason())
                    && given.named()
                    && reading != null
                    && given.taken(reading) == null) {
                return TOKEN_MISSING;
            }
            return OrgOutput.refuse(spec, json, refused);
        } catch (IOException | RuntimeException ex) {
            OrgOutput.failed(spec, json, "the organization could not be set up");
            throw ex;
        }
    }

    private Map<String, @Nullable Object> answer(
            final AccountContext machine, final CommandSpec spec) throws IOException {
        final String named = OrgAccess.settable(withUser(String.valueOf(address)));
        final OrganizationForge held = OrganizationForge.stated(machine).orElse(null);
        final String replaced =
                held == null || held.repository().equals(named) ? null : held.repository();
        if (replaced != null && !replace) {
            // Said first: with --replace the same address would only be refused for this next.
            OrgAccess.requireReadable(machine, named);
            throw new Refused(
                    Refused.EXISTS,
                    "this machine has an organization already: --replace puts this one in its"
                            + " place",
                    null);
        }
        final OrganizationForge organization = OrgAccess.chosen(machine, named, forgeAdapter, held);
        if (replaced != null) {
            // Before this person's card changes: the organization that stays needs the old one.
            OrgAccess.requireSettleable(machine, organization);
        }
        spec.commandLine().getErr().println("porelo: reading the organization's repository");
        spec.commandLine().getErr().flush();
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        checked(
                machine,
                organization,
                replaced,
                state -> {
                    OrgAccess.requireVouched(state);
                    answer.put("name", state.describe().name());
                    answer.put("revision", state.revision());
                    answer.put(
                            "address",
                            org.fuin.porelo.organization.ForgeAddress.withoutUserinfo(named));
                    answer.put("login", keepOwnCard(machine, state));
                    OrgAccess.settle(machine, organization);
                });
        return answer;
    }

    /** An ssh address with its user: Porelo's answers leave it out, and it is always git. */
    private static String withUser(final String given) {
        if (given.contains("@")) {
            return given;
        }
        final String ssh = "ssh://";
        if (given.startsWith(ssh)) {
            return ssh + "git@" + given.substring(ssh.length());
        }
        return given.contains("://") ? given : "git@" + given;
    }

    /**
     * Writes the checkouts named, each seen to be a checkout of this account with a main.
     *
     * @return What each now names, as {@code organization} or {@code project NAME}.
     */
    private Map<String, String> checkouts(final AccountContext machine) throws IOException {
        final Map<String, String> named = new LinkedHashMap<>();
        if (organizationCheckout == null && projectCheckouts.isEmpty()) {
            return named;
        }
        OrgCheckouts settings = OrgCheckouts.of(machine);
        if (organizationCheckout != null) {
            final Path checkout = seen(machine, organizationCheckout);
            settings = settings.withOrganization(checkout);
            named.put("organization", checkout.toString());
        }
        for (final Map.Entry<String, Path> row : projectCheckouts.entrySet()) {
            if (!row.getKey().matches(org.fuin.porelo.core.project.Project.NAME_PATTERN)) {
                throw new Refused(
                        Refused.USAGE,
                        "--project-checkout names no project: " + row.getKey(),
                        null);
            }
            final Path checkout = seen(machine, row.getValue());
            settings = settings.withProject(row.getKey(), checkout);
            named.put("project " + row.getKey(), checkout.toString());
        }
        settings.write(machine);
        return named;
    }

    private static Path seen(final AccountContext machine, final Path checkout) throws IOException {
        final Path absolute = checkout.toAbsolutePath().normalize();
        OrganizationKeeping.found().checkoutMain(machine.runner(), absolute);
        return absolute;
    }

    /**
     * Keeps the card of the one person this machine's agent holds a key of, so that a second
     * machine can write too; without one it only reads. The card is public and every write judges
     * it again, so only a card the forge vouches for is taken, and the agent is asked to list,
     * never to sign.
     */
    private static @Nullable String keepOwnCard(
            final AccountContext machine, final OrganizationQuestions state) throws IOException {
        final Set<String> held = listed(machine, machine.environment().apply(OrgWriting.AGENT));
        final List<OrganizationQuestions.Person> own =
                state.getPersons().stream()
                        .filter(
                                person ->
                                        Organization.TRUSTED.equals(person.state())
                                                && !person.revoked()
                                                && held.contains(person.fingerprint()))
                        .toList();
        if (own.size() != 1) {
            return null;
        }
        final String login = own.getFirst().login();
        final String card = state.getCard(login).orElse(null);
        if (card == null) {
            return null;
        }
        new IdentityStore(machine).keep(card);
        return login;
    }

    private static Set<String> listed(final AccountContext machine, final @Nullable String socket) {
        if (socket == null || socket.isBlank()) {
            return Set.of();
        }
        final Set<String> fingerprints = new HashSet<>();
        try {
            for (final AgentKey key :
                    new SshAgentClient(Path.of(socket), machine::limits).identities()) {
                final String fingerprint = OrgWriting.fingerprintOf(key);
                if (fingerprint != null) {
                    fingerprints.add(fingerprint);
                }
            }
        } catch (VaultException | java.nio.file.InvalidPathException ex) {
            // No agent to ask leaves a machine that reads, which is what it asked for.
            return Set.of();
        }
        return fingerprints;
    }

    /**
     * Settles an organization once it is read: settings a machine could not read one with would
     * only fail later.
     *
     * @param replaced The address of the organization this person replaces, or {@code null}.
     */
    private void checked(
            final AccountContext machine,
            final OrganizationForge organization,
            final @Nullable String replaced,
            final KeptStore.Settling settling)
            throws IOException {
        reading = organization;
        final OrgAccess.Opened opened = opener.lending(given).open(machine, organization);
        try {
            if (replaced == null) {
                settling.settle(opened.store().read(opened.identities()));
            } else {
                opened.store().replace(opened.identities(), replaced, settling);
            }
        } catch (OrganizationUnreachable.Empty ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "that repository is empty: its first owner fills it with porelo org create",
                    null);
        } catch (OrganizationUnreachable ex) {
            throw OrgAccess.unread(
                    machine, ex, "the organization cannot be reached", organization.repository());
        } catch (CommandException ex) {
            throw new Refused(Refused.CANNOT_SAY, "the organization did not answer in time", null);
        } catch (OrganizationException ex) {
            throw new Refused(Refused.REFUSED_STATE, String.valueOf(ex.getMessage()), null);
        }
    }
}
