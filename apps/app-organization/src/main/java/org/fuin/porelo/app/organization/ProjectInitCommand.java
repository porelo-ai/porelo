package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.DefaultNames;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OfferedCredentials;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.ProjectProposal;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Proposes a repository from a checkout. Porelo changes no project file that exists: for a project
 * it answers the entry a project admin adds, and {@code --yes} refuses with it.
 */
@picocli.CommandLine.Command(
        name = "init",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Proposes a project's repository from a checkout.")
public class ProjectInitCommand extends OrgReading {

    /** Stores a credential the person agreed to. */
    @FunctionalInterface
    public interface CredentialStore {

        /**
         * Stores the record, and its secret in the vault.
         *
         * @param record The credential's record.
         * @param secret The secret.
         * @throws IOException When the record cannot be written.
         */
        void store(org.fuin.porelo.core.credential.Credential record, String secret)
                throws IOException;
    }

    private final CredentialStore store;

    /**
     * Constructor.
     *
     * @param store Stores what the person agrees to have stored.
     */
    public ProjectInitCommand(final CredentialStore store) {
        this.store = store;
    }

    @Parameters(paramLabel = "CHECKOUT", description = "The checkout to read.")
    private Path checkout = Path.of("");

    @Option(names = "--name", description = "The repository's name.")
    private @Nullable String name;

    @Option(names = "--project", description = "The project whose file the entry is for.")
    private @Nullable String project;

    @Option(
            names = "--yes",
            description =
                    "Refused: Porelo changes no project file; says the entry a project admin"
                            + " writes.")
    private boolean yes;

    @Option(names = "--central", description = "Where a host takes the repository from.")
    private @Nullable String central;

    @Option(
            names = "--upstream",
            description =
                    "Where a task reads it, on a host its own forge's address. The checkout's"
                            + " address is then where a host takes it from.")
    private @Nullable String upstreamOption;

    @Option(
            names = "--review",
            description = "Whether a merge needs a review: required or optional.")
    private @Nullable String review;

    /** Asks the installed plugin; tests can exercise refusals without a socket. */
    EcosystemDetector detector = EcosystemDetector.INSTALLED;

    /** Asks a person at a terminal whether to store a credential the draft names; tests answer. */
    Offer.Asker asker = Offer.atTerminal() ? TerminalQuestions.asker() : Offer.Asker.NOBODY;

    /** The machine the answer was made on, for the offers that follow a person's reading. */
    private @Nullable AccountContext proposedOn;

    /** What the last answer proposed, for the credentials the tools' settings offered. */
    private @Nullable ProjectProposal proposed;

    @Override
    Map<String, @Nullable Object> answer(AccountContext machine) throws IOException {
        proposedOn = machine;
        proposed = null;
        if (yes && project == null) throw new Refused(Refused.USAGE, "--yes needs --project", null);
        if (project != null) {
            final String cramped = ProjectProposal.crampedProject(project);
            if (cramped != null) throw new Refused(Refused.USAGE, cramped, null);
        }
        refuseCredential("--upstream", upstreamOption);
        refuseCredential("--central", central);
        checkout = checkout.toAbsolutePath().normalize();
        if (!Files.isDirectory(checkout))
            throw new Refused(Refused.USAGE, "CHECKOUT must be a directory", null);
        final var origin = LocalGit.origin(machine.runner(), checkout);
        if (origin.plain() == null)
            throw new Refused(
                    Refused.USAGE, String.valueOf(UnclearAddress.ofOrigin().getMessage()), null);
        final String address = origin.address();
        final String configured = origin.configured();
        final boolean password = holdsPassword(address) || holdsPassword(configured);
        final boolean unsafeAsSet = leftOut(configured);
        final boolean unsafe = unsafeAsSet || leftOut(address);
        String chosen = name;
        if (chosen == null) {
            final String path =
                    (unsafeAsSet ? configured : address)
                            .replaceAll("[?#].*$", "")
                            .replaceAll("/+$", "");
            chosen =
                    address.isEmpty()
                            ? checkout.getFileName().toString()
                            : path.substring(
                                            Math.max(path.lastIndexOf('/'), path.lastIndexOf(':'))
                                                    + 1)
                                    .replaceFirst("\\.git$", "");
            // What an address ends in can be part of its password: said only where it is a name.
            if (!chosen.matches(Repository.NAME_PATTERN)) {
                final Path top = LocalGit.topLevel(machine.runner(), checkout);
                chosen =
                        new DefaultNames(machine.paths().xdg().state())
                                .nameFor((top == null ? checkout : top).toString());
            }
        }
        if (!chosen.matches(Repository.NAME_PATTERN)) {
            throw new Refused(
                    Refused.USAGE,
                    name == null
                            ? "the checkout gives no repository name; give one with --name"
                            : "'"
                                    + name
                                    + "' is not a repository name: lower-case letters, digits,"
                                    + " hyphens and dots between them, starting and ending with a"
                                    + " letter or digit, at most 63 characters",
                    null);
        }
        final String checkedOut = address.isEmpty() || unsafe ? null : address;
        final String upstream = upstreamOption != null ? upstreamOption : checkedOut;
        final String from = central == null && upstreamOption != null ? checkedOut : central;
        final ProjectProposal made =
                new ProjectProposal(
                        chosen,
                        upstream,
                        from,
                        review == null ? null : ProjectRepositoryCommand.review(review),
                        project);
        proposed = made;
        final List<Map<String, Object>> plugins = new ArrayList<>();
        // A yes is refused, as it would change a file that exists: nothing is made, so nothing is
        // looked up, and the proxy goes nowhere.
        final List<String> notes =
                made.propose(
                        proposing(machine),
                        checkout,
                        detector,
                        !yes,
                        done -> plugins.add(done.asMap()));
        final Map<String, @Nullable Object> answer = made.answer();
        answer.put("plugins", plugins);
        answer.put("notes", notes);
        if (unsafe)
            answer.put(
                    "upstream_refusal",
                    password
                            ? "origin holds a password; upstream was left out"
                            : "origin holds a user or token part; upstream was left out");
        if (project != null) {
            answer.put("project", project);
            // The row names the repository only; the project's image and egress stay as the
            // project's file says, so what was found for them is said rather than silently lost.
            answer.put("by_hand", made.byHand());
            final String entry = made.entry();
            answer.put("entry", entry);
            if (yes)
                // Porelo changes no project file that exists: a project admin writes the entry.
                throw new Refused(
                        Refused.BY_HAND,
                        ProjectRepositoryCommand.words(project, "add this entry:\n" + entry),
                        null,
                        entry);
        }
        return answer;
    }

    private static ProjectProposal.Machine proposing(final AccountContext machine) {
        return new ProjectProposal.Machine(
                machine.environment(),
                machine.paths().xdg().home(),
                machine.paths().adapterRoots(),
                machine.limits(),
                () ->
                        machine.credentialRegistry().all().stream()
                                .map(org.fuin.porelo.core.credential.Credential::id)
                                .toList());
    }

    private static boolean holdsPassword(final String address) {
        return address.matches("(?s)^[A-Za-z][A-Za-z0-9+.-]*://[^/@]*:[^/@]*@.*");
    }

    /** Whether origin's address has a user other than ssh's git, a query or a fragment. */
    private static boolean leftOut(final String address) {
        final AddressCredential held = AddressCredential.of(address);
        return held == AddressCredential.SEPARABLE
                || held == AddressCredential.SSH_USER
                        && !address.matches("^(ssh://git@[^/@?#]+/|git@[^/:@]+:).*")
                || address.contains("?")
                || address.contains("#");
    }

    /** Refuses a typed address that holds a password or token, or may; its words hold none. */
    private static void refuseCredential(final String option, final @Nullable String typed) {
        if (typed == null) return;
        final AddressCredential held = AddressCredential.of(typed);
        if (held == AddressCredential.UNCLEAR || held == AddressCredential.SEPARABLE)
            throw new Refused(
                    Refused.USAGE,
                    option + " may hold a password or token; give an address without one",
                    null);
    }

    @Override
    void text(Map<String, @Nullable Object> answer) {
        for (final String each : String.valueOf(answer.get("draft")).split("\n", -1)) line(each);
        for (String field :
                List.of(
                        "upstream_refusal",
                        "disagreements",
                        "unplaced",
                        "not_placed",
                        "by_hand",
                        "credentials_offered",
                        "refused",
                        "notes",
                        "plugins"))
            if (answer.containsKey(field))
                line(
                        (field.equals("plugins") ? "adapters" : field)
                                + ": "
                                + org.fuin.porelo.contracts.base.Json.write(answer.get(field)));
        if (answer.get("entry") instanceof String entry) {
            line("entry: add this to the project.yml of the project's own repository:");
            for (final String each : entry.stripTrailing().split("\n", -1)) line(each);
        }
        // Only here, where a person reads the answer: with --json a program reads it, and nobody
        // is asked.
        final ProjectProposal left = proposed;
        if (left != null) left.containers().help().forEach(this::line);
        if (left != null)
            for (final OfferedCredentials.Left each : left.notOfferedCredentials())
                line(each.words());
        final AccountContext machine = proposedOn;
        if (machine != null) {
            offerSettingsCredentials(machine);
        }
    }

    /**
     * Offers each credential a build tool's own settings hold, once, at a terminal, with one
     * question for each: {@code y} stores it under the suggested id, another id stores it under
     * that one, anything else leaves it. A secret the tool keeps in the clear is asked of its
     * adapter after the answer and written to the vault at once; one it keeps encrypted with a
     * password only the person knows is typed at the terminal by the command that stores the
     * record. The secret is in no answer, line or argument here.
     *
     * @param machine The machine.
     */
    private void offerSettingsCredentials(final AccountContext machine) {
        final ProjectProposal made = proposed;
        if (asker == Offer.Asker.NOBODY || made == null || made.offeredCredentials().isEmpty())
            return;
        // Where no vault is kept nothing can be stored, so nothing is asked.
        if (!Files.exists(machine.paths().vault().vaultFile())) return;
        if (machine.readableCredentials().isEmpty()) {
            saying(
                    "the vault is locked or does not open, so the credentials the tools' settings"
                            + " hold are not offered; unlock it with 'porelo vault unlock', then"
                            + " run this again");
            return;
        }
        final java.nio.file.Path home = machine.paths().xdg().home();
        // A tool's server serves several offers with its one secret: asked once, stored for each.
        final Map<String, String> secrets = new java.util.HashMap<>();
        for (final OfferedCredentials.Proposed each : made.offeredCredentials()) {
            String id = null;
            while (true) {
                final String given =
                        asker.ask(
                                "Store "
                                        + each.words()
                                        + " from the settings of "
                                        + each.adapter()
                                        + "? [y/N, or another id]");
                if (given == null) return;
                final String chosen = given.strip();
                final String lower = chosen.toLowerCase(java.util.Locale.ROOT);
                if (lower.equals("y") || lower.equals("yes")) {
                    id = each.id();
                    break;
                }
                if (lower.isEmpty() || lower.equals("n") || lower.equals("no")) break;
                if (chosen.matches(
                        org.fuin.porelo.core.project.ToolRepository.CREDENTIAL_PATTERN)) {
                    id = chosen;
                    break;
                }
                saying(
                        "that is no credential id: a lower-case letter, then lower-case letters,"
                                + " digits and '-', at most 63 of them; answer y, n or an id");
            }
            if (id == null) continue;
            try {
                final org.fuin.porelo.core.credential.Credential record = each.recordAs(id);
                if (each.offer().typed()) {
                    final List<String> run = new ArrayList<>(List.of(PoreloBinary.path()));
                    final List<String> arguments = CredentialWords.storeArgumentsFor(record);
                    run.addAll(arguments.subList(1, arguments.size()));
                    if (machine.exec().applyAsInt(run) != 0)
                        saying("'" + id + "' was not stored; run the command that stores it again");
                    continue;
                }
                final var plugin =
                        org.fuin.porelo.ecosystem.api.InstalledEcosystems.all(
                                        machine.paths().adapterRoots(), machine.limits())
                                .stream()
                                .filter(one -> one.name().equals(each.adapter()))
                                .findFirst()
                                .orElse(null);
                if (plugin == null) {
                    saying("'" + id + "' was not stored: " + each.adapter() + " is gone");
                    continue;
                }
                // Asked only now, after the answer; handed to the vault at once and held nowhere.
                String secret = secrets.get(each.offer().id());
                if (secret == null) {
                    secret =
                            detector.offeredSecret(
                                    plugin, checkout, home, each.offer().id(), machine.limits());
                    secrets.put(each.offer().id(), secret);
                }
                // As 'porelo credentials declare' stores it, the secret to the vault at once.
                store.store(record, secret);
                saying("stored the credential '" + id + "'");
            } catch (org.fuin.porelo.ecosystem.api.OfferGone ex) {
                saying("'" + id + "' was not stored: its secret is no longer in your settings");
            } catch (org.fuin.porelo.core.credential.CredentialException
                    | org.fuin.porelo.ecosystem.api.EcosystemRefused
                    | org.fuin.porelo.ecosystem.api.EcosystemException
                    | IOException ex) {
                // What an adapter or a store refuses may quote a stranger's words: not repeated.
                saying("'" + id + "' was not stored: " + describing(ex));
            }
        }
    }

    private static String describing(final Exception ex) {
        return ex instanceof org.fuin.porelo.core.credential.CredentialRefusal refusal
                ? String.valueOf(refusal.getMessage())
                : ex instanceof org.fuin.porelo.ecosystem.api.EcosystemRefused
                        ? "the adapter holds no plain secret for it"
                        : "it could not be asked or written";
    }
}
