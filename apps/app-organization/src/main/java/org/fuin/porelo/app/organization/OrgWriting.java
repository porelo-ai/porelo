package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.organization.access.Refusals;
import org.fuin.porelo.vault.AgentKey;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SshAgentClient;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

/**
 * A command that changes the organization. The acting person is never an argument: it is whoever's
 * own card this machine holds, signing through their agent.
 */
public abstract class OrgWriting extends OrgReading {

    /**
     * Who acts, and what they act on.
     *
     * @param writes The changes.
     * @param acting The person.
     * @param key Their key as the agent serves it, which signs what a change carries.
     * @param files A project's own file, changed by that key.
     */
    record Session(
            OrganizationWrites writes,
            OrganizationWrites.Acting acting,
            AgentKey key,
            ProjectFiles files) {}

    /** Opens the changes; replaced by a test, which has no agent or forge. */
    @FunctionalInterface
    interface Opener {
        Session open(AccountContext machine) throws IOException;
    }

    static final String AGENT = "SSH_AUTH_SOCK";

    @Option(names = "--base", description = "The revision it was made against.")
    private @Nullable String base;

    @Option(names = "--id", description = "Names the change: asked again, the same answer.")
    private @Nullable String id;

    @Mixin final GivenToken given = new GivenToken();

    Opener session = machine -> at(machine, OrgAccess.required(machine), opener, given);

    /** Reads what a change stands on; replaced by a test, which has no organization. */
    @FunctionalInterface
    interface Ground {
        @Nullable String of(AccountContext machine, OrgAccess.Opener opener) throws IOException;
    }

    Ground ground = (machine, opener) -> current(machine, opener, given);

    /**
     * Makes the change.
     *
     * @param machine The machine.
     * @param opened Who acts.
     * @param change Against which state, under which id.
     * @return What it made.
     * @throws IOException When something unexpected happened; the change may have been made.
     */
    abstract OrganizationWrites.Written write(
            AccountContext machine, Session opened, OrganizationWrites.Change change)
            throws IOException;

    @Override
    Map<String, @Nullable Object> answer(final AccountContext machine) throws IOException {
        final boolean reads = "organization".equals(of());
        given.check(reads, "a change of the organization itself");
        final Session opened = session.open(machine);
        final String named = id == null ? "org-" + UUID.randomUUID() : id;
        // A project's own file has its own revisions, and its command reads the organization.
        final @Nullable String standing = reads ? ground.of(machine, opener) : null;
        final OrganizationWrites.Change change;
        try {
            change =
                    new OrganizationWrites.Change(
                            opened.acting(), base == null ? standing : base, named);
        } catch (IllegalArgumentException ex) {
            throw new Refused(Refused.USAGE, String.valueOf(ex.getMessage()), null);
        }
        final OrganizationWrites.Written written;
        try {
            written = write(machine, opened, change);
            forgetRepositories(machine);
        } catch (Refused ex) {
            throw shutVaultNamed(machine, ex);
        } catch (OrganizationUnreachable ex) {
            forgetRepositories(machine);
            throw new Refused(
                    Refused.CANNOT_SAY,
                    (ex instanceof OrganizationUnreachable.NotTaken
                                    ? ex.getMessage() + ": ask again with --id "
                                    : ForgeAddress.withoutUserinfoIn(
                                                    String.valueOf(ex.getMessage()))
                                            + "; the change may have been made: ask again with"
                                            + " --id ")
                            + named,
                    null);
        }
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("revision", written.revision());
        answer.put("id", written.id());
        answer.put("again", written.again());
        answer.put("of", of());
        more(answer);
        return answer;
    }

    /**
     * Returns the project whose repositories this command changes.
     *
     * @return It, or {@code null} when it changes none.
     */
    @Nullable String repositoriesOf() {
        return null;
    }

    /** What was counted before the change no longer says how many repositories there are. */
    private void forgetRepositories(final AccountContext machine) {
        final String project = repositoriesOf();
        if (project == null) {
            return;
        }
        try {
            ProjectNumbers.of(machine).drop(project);
        } catch (IOException ex) {
            saying("the number of the project's repositories stays as it was: " + ex.getMessage());
        }
    }

    /**
     * A change the forge could not judge while the vault holding the person's token is shut is the
     * shut vault's refusal: checking a token nobody can read is no way on, opening it is. Any other
     * refusal, or one where a token was lent from elsewhere, keeps its own words.
     */
    private static Refused shutVaultNamed(final AccountContext machine, final Refused refused)
            throws IOException {
        if (!Refusals.couldNotJudge(refused)
                || machine.readableCredentials().isPresent()
                || OrgAccess.organization(machine)
                        .map(at -> OrganizationAccess.forgeToken(machine, at))
                        .isPresent()) {
            return refused;
        }
        return new Refused(
                Refused.VAULT_SHUT,
                "this computer's Porelo-Vault is shut, so your forge token could not be lent to"
                        + " read the organization: open it with 'porelo vault unlock --passphrase-command' and ask"
                        + " again",
                refused.revision());
    }

    /**
     * Returns the revision the person named.
     *
     * @return It, or {@code null} when none was named.
     */
    final @Nullable String base() {
        return base;
    }

    /**
     * Returns the id the person named.
     *
     * @return It, or {@code null} when none was named.
     */
    final @Nullable String id() {
        return id;
    }

    /** Resumes an interrupted operation without changing the revision or id it first used. */
    final void resume(final String revision, final String named) {
        if ((base != null && !base.equals(revision)) || (id != null && !id.equals(named))) {
            throw new Refused(
                    Refused.USAGE,
                    "a leave is unfinished: ask again with --id "
                            + named
                            + " and its original base",
                    null);
        }
        base = revision;
        id = named;
    }

    @Override
    void text(final Map<String, @Nullable Object> answer) {
        line(
                (Boolean.TRUE.equals(answer.get("again")) ? "Already made" : "Made")
                        + " at "
                        + answer.get("revision")
                        + ", under the id "
                        + answer.get("id"));
        if (answer.get("note") instanceof String note) {
            line(note);
        }
    }

    /**
     * Reads the revision a write stands on, through the trust record: a forge serving an older
     * state must not get a change signed on it.
     *
     * @param machine The machine.
     * @param opener How the store is opened.
     * @param given The token a person offered, asked for once the read waits for it.
     * @return The revision, or {@code null} when nothing is accepted yet.
     * @throws IOException When something unexpected happened.
     * @throws Refused {@code refused-state} when the organization went back, {@code cannot-say}
     *     when it cannot be reached.
     */
    static @Nullable String current(
            final AccountContext machine, final OrgAccess.Opener opener, final GivenToken given)
            throws IOException {
        final OrganizationForge organization = OrgAccess.required(machine);
        final OrgAccess.Reading reading = OrgAccess.read(machine, opener);
        if (reading.stale() || !given.wanted(machine, reading.answers())) {
            return standing(reading);
        }
        // Asked here, with nothing held: the read itself holds this machine's record.
        given.read(machine, organization);
        return current(machine, opener.lending(given));
    }

    /** As {@link #current(AccountContext, OrgAccess.Opener, GivenToken)}, taking no token. */
    static @Nullable String current(final AccountContext machine, final OrgAccess.Opener opener)
            throws IOException {
        return standing(OrgAccess.read(machine, opener));
    }

    private static @Nullable String standing(final OrgAccess.Reading reading) {
        if (reading.stale()) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the organization cannot be reached to say who may, or what this stands on",
                    null);
        }
        return reading.answers().revision();
    }

    /**
     * Adds what this command's answer holds beside what every write's holds.
     *
     * @param answer The answer.
     */
    void more(final Map<String, @Nullable Object> answer) {
        // Most hold nothing more.
    }

    /**
     * Returns whose revision the answer's is.
     *
     * @return {@code organization}, unless a command changes something else.
     */
    String of() {
        return "organization";
    }

    /** Reads a file a person names, saying nothing of what it holds. */
    static String file(final Path file, final String option) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) > 1024 * 1024) {
            throw new Refused(Refused.USAGE, option + " names no card's file", null);
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (java.nio.charset.MalformedInputException ex) {
            throw new Refused(Refused.USAGE, option + " names no card's file", null);
        }
    }

    /**
     * Opens the changes of the organization at an address, for this machine's person.
     *
     * @param machine The machine.
     * @param organization The address and its forge's adapter.
     * @param opener How the forge is asked.
     * @param given The token a person offered, asked for once the change waits for it.
     * @return Who acts, and what they act on.
     * @throws IOException When the person's card cannot be read.
     */
    static Session at(
            final AccountContext machine,
            final OrganizationForge organization,
            final OrgAccess.Opener opener,
            final GivenToken given)
            throws IOException {
        return at(
                machine,
                organization,
                given.over(
                        machine,
                        organization,
                        opener.open(machine, organization).identities(),
                        token -> opener.open(machine, organization, token).identities()));
    }

    /**
     * As {@link #at(AccountContext, OrganizationForge, OrgAccess.Opener, GivenToken)}, taking no
     * token.
     */
    static Session at(final AccountContext machine, final OrganizationForge organization)
            throws IOException {
        return at(machine, organization, OrgAccess.REAL.open(machine, organization).identities());
    }

    private static Session at(
            final AccountContext machine,
            final OrganizationForge organization,
            final IdentitySource identities)
            throws IOException {
        final PersonCard card = ownCard(machine);
        final String socket = machine.environment().apply(AGENT);
        final AgentKey key = served(machine, socket, card.fingerprint());
        final String own = PersonCard.keyLine(key);
        final FetchAccess pushing =
                OrganizationAccess.lent(machine, String.valueOf(socket), organization);
        final CommitSigning signing = CommitSigning.agent(String.valueOf(socket));
        return new Session(
                OrganizationKeeping.found()
                        .writes(
                                machine.runner(),
                                organization.repository(),
                                organization.address().organization(),
                                pushing,
                                identities,
                                signing),
                new OrganizationWrites.Acting(card.login(), own),
                key,
                OrganizationKeeping.found()
                        .projectFiles(
                                machine.runner(),
                                pushing,
                                signing,
                                OrgAccess.projectFiles(machine)));
    }

    /**
     * Returns the text of this machine's person's card.
     *
     * @param machine The machine.
     * @return The card, as filed.
     * @throws IOException When it cannot be read.
     */
    static String ownCardText(final AccountContext machine) throws IOException {
        final Path file = machine.paths().xdg().config().resolve("identity/card");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new Refused(Refused.NO_CARD, "this machine holds no card of yours", null);
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    static PersonCard ownCard(final AccountContext machine) throws IOException {
        try {
            return PersonCard.read(ownCardText(machine), "own card");
        } catch (CardException ex) {
            throw new Refused(Refused.NO_CARD, "this machine's card does not read", null);
        }
    }

    static AgentKey served(
            final AccountContext machine, final @Nullable String socket, final String fingerprint) {
        if (socket == null || socket.isBlank()) {
            throw noKey(fingerprint);
        }
        final List<AgentKey> keys;
        try {
            keys = new SshAgentClient(Path.of(socket), machine::limits).identities();
        } catch (VaultException | java.nio.file.InvalidPathException ex) {
            throw noKey(fingerprint);
        }
        for (final AgentKey key : keys) {
            if (fingerprint.equals(fingerprintOf(key))) {
                return key;
            }
        }
        throw noKey(fingerprint);
    }

    static @Nullable String fingerprintOf(final AgentKey key) {
        try {
            return PersonCard.fingerprint(PersonCard.keyLine(key));
        } catch (CardException | IllegalArgumentException ex) {
            // An agent holds other kinds of key too; none of those is a card's.
            return null;
        }
    }

    private static Refused noKey(final String fingerprint) {
        return new Refused(
                Refused.NO_KEY,
                "the ssh-agent does not serve " + fingerprint + ", your card's key",
                null);
    }
}
