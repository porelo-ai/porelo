package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.RepositoryState;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;

/**
 * What founding an organization at an address needs, and how each need stands, asked by the calls
 * the founding itself makes. It writes nothing, here or on the forge, and no answer holds a token.
 */
final class OrgCreateCheck {

    private static final String READY = "ready";

    private static final String MISSING = "missing";

    private static final String CANNOT_TELL = "cannot-tell";

    private static final String NOT_KNOWN = "not-known-until-created";

    /** The first step of a move that would show a permission the forge does not say. */
    private static final Map<String, String> SHOWN_BY =
            Map.of(
                    "members", "shown by the first read of the organization",
                    "administration", "shown by a project's opening",
                    "contents", "shown by the first push",
                    "workflows", "shown by the first push of a workflow change");

    /** What is asked of the forge; a test has one of its own. */
    interface Forge {
        /**
         * Reports what the repository holds.
         *
         * @return What it holds.
         * @throws IOException When it cannot be asked.
         */
        RepositoryState repository() throws IOException;

        /**
         * Reports whether the vault that may hold the token is shut, so the token cannot be read.
         *
         * @return Whether it is.
         */
        boolean vaultShut();

        /**
         * Reports whose the token is.
         *
         * @return The answer.
         */
        ForgeDirectory.TokenAccount token();

        /**
         * Reports how far the token a move administers the organization with reaches there.
         *
         * @return One reach per need, none without a token declared for it.
         */
        List<ForgeDirectory.Reach> tokenReach();

        /**
         * Reports whether a login owns the organization.
         *
         * @param login The login.
         * @return The answer, empty when the forge did not say.
         */
        Optional<Boolean> owns(String login);

        /**
         * Lists a login's authentication keys.
         *
         * @param login The login.
         * @return The keys, empty when the forge did not say.
         */
        Optional<List<String>> authenticationKeys(String login);

        /**
         * Lists a login's signing keys.
         *
         * @param login The login.
         * @return The keys, empty when the forge did not say.
         */
        Optional<List<String>> signingKeys(String login);
    }

    /** Opens what is asked at an address; replaced by a test. */
    @FunctionalInterface
    interface Asker {
        Forge ask(AccountContext machine, OrganizationForge organization);
    }

    private OrgCreateCheck() {}

    /** The forge at an address, by the same calls a founding makes. */
    static Forge real(final AccountContext machine, final OrganizationForge organization) {
        final String address = organization.repository();
        final ForgeAddress origin = organization.address();
        return new Forge() {
            private @Nullable ForgeDirectory asked;

            /** Made once the repository was read: that opens a shut vault at a terminal. */
            private ForgeDirectory directory() {
                if (asked == null) {
                    asked =
                            ForgeServices.directory(
                                    machine,
                                    organization,
                                    origin,
                                    OrganizationAccess.forgeToken(machine, organization));
                }
                return asked;
            }

            @Override
            public boolean vaultShut() {
                return machine.readableCredentials().isEmpty();
            }

            @Override
            public RepositoryState repository() throws IOException {
                return OrganizationKeeping.found()
                        .repositoryState(
                                address,
                                machine.runner(),
                                OrganizationAccess.lent(
                                        machine,
                                        machine.environment().apply("SSH_AUTH_SOCK"),
                                        organization));
            }

            @Override
            public ForgeDirectory.TokenAccount token() {
                return directory().tokenAccount();
            }

            @Override
            public List<ForgeDirectory.Reach> tokenReach() {
                try {
                    // A move makes repositories and read keys with the admin token alone.
                    return ForgeServices.directory(
                                    machine,
                                    organization,
                                    origin,
                                    OrganizationAccess.adminToken(machine, organization))
                            .tokenReach(origin.organization(), origin.repository());
                } catch (IllegalArgumentException ex) {
                    // A name the forge's API would not take is no answer about the token.
                    return List.of();
                }
            }

            @Override
            public Optional<Boolean> owns(final String login) {
                return directory().owns(origin.organization(), login);
            }

            @Override
            public Optional<List<String>> authenticationKeys(final String login) {
                return directory().authenticationKeys(login);
            }

            @Override
            public Optional<List<String>> signingKeys(final String login) {
                return directory().foundingSigningKeys(login);
            }
        };
    }

    /**
     * Asks each need in the order a person meets it.
     *
     * @param machine The machine.
     * @param address The address asked about.
     * @param replace Whether the founding would replace the organization this machine has.
     * @param forgeAdapter The adapter of the forge a person names, or {@code null}.
     * @param asker Opens what is asked, once the forge's adapter is settled.
     * @return The answer.
     * @throws IOException When this machine's own files cannot be read.
     */
    static Map<String, @Nullable Object> answer(
            final AccountContext machine,
            final String address,
            final boolean replace,
            final @Nullable String forgeAdapter,
            final Asker asker)
            throws IOException {
        final ForgeAddress origin = ForgeAddress.of(address);
        final boolean ssh = !address.startsWith("https://");
        final List<Map<String, Object>> needs = new ArrayList<>();
        final OrganizationForge held = OrganizationForge.stated(machine).orElse(null);
        needs.add(
                held != null && !held.repository().equals(address) && !replace
                        ? need(
                                "this-machine",
                                MISSING,
                                "this machine has another organization",
                                "ask with --replace to put this one in its place")
                        : need("this-machine", READY, "it can follow this address", ""));
        OrganizationKeeping.found().requirePrograms(machine.runner());
        if (forgeAdapter == null
                && held != null
                && held.repository().equals(address)
                && held.adapter() != null
                && !held.served(machine)) {
            return unasked(
                    machine,
                    address,
                    needs,
                    adapter(
                            MISSING,
                            OrgAccess.unserved(held),
                            "install it, or ask with --forge-adapter NAME",
                            held.fitting(machine)));
        }
        final OrganizationForge organization;
        try {
            organization = OrgAccess.chosen(machine, address, forgeAdapter, held);
        } catch (Refused ex) {
            if (ex.forgeAdapters().isEmpty()) {
                throw ex;
            }
            return unasked(
                    machine,
                    address,
                    needs,
                    adapter(
                            MISSING,
                            "several installed forge adapters fit " + origin.forge(),
                            "ask with --forge-adapter NAME",
                            ex.forgeAdapters()));
        }
        final String fitting = organization.adapter();
        if (fitting != null) {
            needs.add(adapter(READY, fitting + " serves " + origin.forge(), "", List.of(fitting)));
        }
        final Forge forge = asker.ask(machine, organization);
        final @Nullable PersonCard card = card(machine, needs);
        // Asked first, said in its place: reading it opens a shut vault, which the token needs.
        final List<Map<String, Object>> repository = new ArrayList<>();
        repository(address, ssh, held != null, forge, repository);
        token(
                origin,
                forge,
                card,
                () -> OrganizationAccess.forgeTokenStep(machine, organization),
                needs);
        if (card != null) {
            listed(card, origin, forge, needs);
        }
        needs.addAll(repository);
        needs.add(
                need(
                        "push",
                        NOT_KNOWN,
                        "only the push itself says whether the forge takes it",
                        ""));
        return answer(address, ssh, needs);
    }

    /** Answers without the forge: it is asked through its adapter, and none is settled. */
    private static Map<String, @Nullable Object> unasked(
            final AccountContext machine,
            final String address,
            final List<Map<String, Object>> needs,
            final Map<String, Object> adapter)
            throws IOException {
        needs.add(adapter);
        card(machine, needs);
        return answer(address, !address.startsWith("https://"), needs);
    }

    private static Map<String, @Nullable Object> answer(
            final String address, final boolean ssh, final List<Map<String, Object>> needs) {
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("address", ForgeAddress.withoutUserinfo(address));
        answer.put("ready", needs.stream().noneMatch(each -> MISSING.equals(each.get("state"))));
        answer.put("followable", ssh);
        answer.put("needs", List.copyOf(needs));
        return answer;
    }

    /**
     * The lines of the answer for a person.
     *
     * @param needs The answer's needs.
     * @return One line for each.
     */
    static List<String> lines(final List<?> needs) {
        final List<String> lines = new ArrayList<>();
        for (final Object each : needs) {
            if (each instanceof Map<?, ?> need) {
                final Object next = need.get("next");
                lines.add(
                        need.get("name")
                                + " "
                                + need.get("state")
                                + ": "
                                + need.get("words")
                                + (next == null || "".equals(next) ? "" : "; next: " + next));
            }
        }
        return lines;
    }

    private static @Nullable PersonCard card(
            final AccountContext machine, final List<Map<String, Object>> needs)
            throws IOException {
        final PersonCard card;
        try {
            card = OrgWriting.ownCard(machine);
        } catch (Refused ex) {
            needs.add(
                    need(
                            "card",
                            MISSING,
                            String.valueOf(ex.getMessage()),
                            "porelo identity create"));
            return null;
        }
        needs.add(
                card.signedAsItMustBe()
                        ? need("card", READY, "your card is here, for " + card.login(), "")
                        : need(
                                "card",
                                MISSING,
                                "your card here is not signed as it must be",
                                "see what porelo identity show says of it"));
        try {
            OrgWriting.served(
                    machine, machine.environment().apply("SSH_AUTH_SOCK"), card.fingerprint());
            needs.add(need("key", READY, "your agent serves " + card.fingerprint(), ""));
        } catch (Refused ex) {
            needs.add(
                    need(
                            "key",
                            MISSING,
                            "your agent does not serve " + card.fingerprint(),
                            "open the key store that holds it, or add it to your agent"));
        }
        return card;
    }

    private static void token(
            final ForgeAddress origin,
            final Forge forge,
            final @Nullable PersonCard card,
            final Supplier<OrganizationAccess.TokenStep> declare,
            final List<Map<String, Object>> needs) {
        final ForgeDirectory.TokenAccount account = forge.token();
        switch (account.state()) {
            case NONE ->
                    needs.add(
                            forge.vaultShut()
                                    ? need(
                                            "token",
                                            CANNOT_TELL,
                                            "the vault is shut, so its token cannot be read",
                                            "porelo vault unlock")
                                    : missing(
                                            "the forge must say that you own this organization,"
                                                    + " and that takes a token",
                                            ", given to the next step on standard input",
                                            declare.get()));
            case REFUSED ->
                    needs.add(
                            missing(
                                    "the forge refused the token",
                                    ": give the next step another on standard input",
                                    declare.get()));
            case NOT_REACHED ->
                    needs.add(
                            need(
                                    "token",
                                    CANNOT_TELL,
                                    "the forge did not answer",
                                    "see that it can be reached"));
            case CANNOT_SAY ->
                    needs.add(
                            need(
                                    "token",
                                    CANNOT_TELL,
                                    "the forge will not say whose this token is",
                                    "see that it is your account's"));
            case ACCEPTED -> {
                final String login =
                        String.valueOf(account.login()).replaceAll("[\\p{Cc}\\p{Cf}]", "?");
                // Another's token may still say who owns it, and that is what a founding asks.
                needs.add(
                        need(
                                "token",
                                READY,
                                card == null || login.equalsIgnoreCase(card.login())
                                        ? "the forge takes it, as " + login + "'s"
                                        : "the forge takes it as "
                                                + login
                                                + "'s, not "
                                                + card.login()
                                                + "'s",
                                ""));
            }
        }
        if (account.state() == ForgeDirectory.TokenState.ACCEPTED
                || account.state() == ForgeDirectory.TokenState.CANNOT_SAY) {
            reach(forge.tokenReach(), needs);
        }
        if (card != null) {
            owner(card, origin, forge, needs);
        }
    }

    /** The token is missing; only a command takes one on standard input. */
    private static Map<String, Object> missing(
            final String words, final String given, final OrganizationAccess.TokenStep step) {
        return need("token", MISSING, step.command() ? words + given : words, step.text());
    }

    /**
     * Says whether the token reaches what a move asks of it: a permission the forge says it lacks
     * is missing, named as the forge names it, so the token is made right before a server is
     * rented; one the forge does not say is untold, with the step that would show it.
     */
    private static void reach(
            final List<ForgeDirectory.Reach> reaches, final List<Map<String, Object>> needs) {
        final List<String> missing = new ArrayList<>();
        final List<String> untold = new ArrayList<>();
        for (final ForgeDirectory.Reach reach : reaches) {
            final String named = reach.permission() + " (" + reach.need() + ")";
            switch (reach.state()) {
                case MISSING -> missing.add(named);
                case CANNOT_TELL -> untold.add(named + ", " + SHOWN_BY.get(reach.need()));
                case READY -> {}
            }
        }
        if (!missing.isEmpty()) {
            needs.add(
                    need(
                            "token-reach",
                            MISSING,
                            "the token lacks " + String.join(", ", missing),
                            "give the token each of these on the forge's token page"));
        } else if (!untold.isEmpty() || reaches.isEmpty()) {
            needs.add(
                    need(
                            "token-reach",
                            CANNOT_TELL,
                            reaches.isEmpty()
                                    ? "the forge was not asked what the token may do"
                                    : "the forge does not say whether the token has "
                                            + String.join("; ", untold),
                            "see on the forge's token page that it has each of these"));
        } else {
            needs.add(need("token-reach", READY, "the token reaches what a move asks of it", ""));
        }
    }

    private static void owner(
            final PersonCard card,
            final ForgeAddress origin,
            final Forge forge,
            final List<Map<String, Object>> needs) {
        final Optional<Boolean> owns = forge.owns(card.login());
        if (owns.isEmpty()) {
            needs.add(
                    need(
                            "owner",
                            CANNOT_TELL,
                            "the forge did not say who owns " + origin.organization(),
                            "see that the token may read the organization's members"));
        } else if (owns.orElseThrow()) {
            needs.add(need("owner", READY, card.login() + " owns " + origin.organization(), ""));
        } else {
            needs.add(
                    need(
                            "owner",
                            MISSING,
                            card.login() + " does not own " + origin.organization(),
                            "have an owner make " + card.login() + " one on the forge"));
        }
    }

    private static void listed(
            final PersonCard card,
            final ForgeAddress origin,
            final Forge forge,
            final List<Map<String, Object>> needs) {
        final String page = "add it at " + origin.forge() + " for " + card.login();
        final Optional<List<String>> authentication = forge.authenticationKeys(card.login());
        final boolean authenticates =
                authentication.isPresent()
                        && PersonCard.lists(authentication.orElseThrow(), card.fingerprint());
        if (authenticates) {
            needs.add(need("key-listed", READY, "the forge lists it to log in", ""));
            return;
        }
        final Optional<List<String>> signing = forge.signingKeys(card.login());
        final boolean signs =
                signing.isPresent() && PersonCard.lists(signing.orElseThrow(), card.fingerprint());
        if (signs) {
            needs.add(need("key-listed", READY, "the forge lists it to sign with", ""));
        } else if (authentication.isEmpty() || signing.isEmpty()) {
            needs.add(
                    need(
                            "key-listed",
                            CANNOT_TELL,
                            "the forge did not say all it lists, as under a rate limit",
                            "ask again later"));
        } else {
            needs.add(need("key-listed", MISSING, "the forge does not list your key", page));
        }
    }

    private static void repository(
            final String address,
            final boolean ssh,
            final boolean follows,
            final Forge forge,
            final List<Map<String, Object>> needs)
            throws IOException {
        final RepositoryState state;
        try {
            state = forge.repository();
        } catch (OrganizationUnreachable ex) {
            final Refused said = OrgAccess.unreached(ex, "the repository cannot be read", address);
            if (Refused.UNKNOWN_HOST_KEY.equals(said.reason())) {
                needs.add(
                        need(
                                "host-key",
                                MISSING,
                                "the forge's ssh host key is not trusted on this machine",
                                "porelo credentials trust-host " + HostKeys.nameOf(address)));
            } else {
                needs.add(
                        need(
                                "repository",
                                MISSING,
                                "the repository cannot be read with what this machine has",
                                ssh
                                        ? "see that your key may read it"
                                        : "see that the token may read it"));
            }
            needs.add(need("empty", CANNOT_TELL, "it could not be read", ""));
            return;
        }
        if (ssh) {
            needs.add(need("host-key", READY, "the forge's ssh host key is trusted", ""));
        }
        if (state == RepositoryState.NOT_THERE) {
            needs.add(
                    need(
                            "repository",
                            MISSING,
                            "the repository does not exist, or may not be seen",
                            "make it on the forge first, empty"));
            needs.add(need("empty", CANNOT_TELL, "it could not be read", ""));
            return;
        }
        needs.add(need("repository", READY, "it can be read", ""));
        needs.add(
                state == RepositoryState.EMPTY
                        ? need("empty", READY, "it holds nothing", "")
                        : need(
                                "empty",
                                MISSING,
                                "the repository is not empty",
                                ssh
                                        ? "name an empty one, or follow this one with porelo setup"
                                                + " --organization "
                                                + address
                                                + (follows ? " --replace" : "")
                                        : "name an empty one"));
    }

    private static Map<String, Object> adapter(
            final String state,
            final String words,
            final String next,
            final List<String> adapters) {
        final Map<String, Object> need = need("forge-adapter", state, words, next);
        need.put("forge_adapters", List.copyOf(adapters));
        return need;
    }

    private static Map<String, Object> need(
            final String name, final String state, final String words, final String next) {
        final Map<String, Object> need = new LinkedHashMap<>();
        need.put("name", name);
        need.put("state", state);
        need.put("words", words);
        need.put("next", next);
        return need;
    }
}
