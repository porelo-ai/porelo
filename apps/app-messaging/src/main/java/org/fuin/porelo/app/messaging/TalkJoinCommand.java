package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.CredentialAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Lets a person into a project's conversation - its room - with an account made for them, and shows
 * the login once.
 *
 * <p>Being in the conversation lets them read and write there. Their messages reach a task only
 * once their key is listed for a peer, as anyone's.
 */
@Command(
        name = "join",
        mixinStandardHelpOptions = true,
        description = "Lets a person into a project's conversation, and shows their login once.")
public class TalkJoinCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<project>", description = "Project name.")
    private String projectName;

    @Parameters(index = "1", paramLabel = "<person>", description = "Whom the account is for.")
    private String person;

    @Option(names = "--reset", description = "Give the person's existing account a new password.")
    private boolean reset;

    @Option(
            names = "--into-vault",
            paramLabel = "<entry>",
            description =
                    "Keeps the person's access token in the vault as a credential with this id and"
                            + " shows no password, for an agent whose output is its transcript.")
    private @Nullable String intoVault;

    @Option(
            names = "--display",
            paramLabel = "<name>",
            description =
                    "The name the conversation shows for the person, which is how others address"
                            + " them there.")
    private @Nullable String display;

    /** The most a transport's account name may be before it is refused as no name. */
    private static final int MOST_LOGIN = 255;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Project project = GateSupport.byName(context, projectName);
        if (noConversation(project, err)) {
            return 64;
        }
        // Handed on as its own argument, a name like "--reset" would reach the transport as a flag.
        if (display != null && display.startsWith("-")) {
            err.println(
                    "porelo: '"
                            + display
                            + "' cannot be a display name, since it reads as an option");
            err.flush();
            return 64;
        }
        // Asked before the account is made: an account whose login nobody keeps is one too many.
        org.fuin.porelo.vault.VaultFile.@Nullable Opener way = null;
        Credential.@Nullable Instance homeserver = null;
        if (intoVault != null) {
            if (!Credential.ID.matcher(intoVault).matches()) {
                err.println("porelo: '" + intoVault + "' is not an id a credential can have");
                err.flush();
                return 64;
            }
            try {
                homeserver = new TaskConversations(context).homeserver(project);
            } catch (TransportLifecycle.Refused ex) {
                err.println("porelo: " + ex.getMessage());
                err.flush();
                return ex.code() == 64 ? 64 : 69;
            }
            if (homeserver == null) {
                err.println(
                        "porelo: the conversation's homeserver is not one a credential can name"
                                + " (plain https, plain http on this machine's loopback, or a"
                                + " host's gate by its name under .localhost; a gate on a socket"
                                + " has no address), so the login could not be kept");
                err.flush();
                return 64;
            }
            final String clash = clash(intoVault, homeserver);
            if (clash != null) {
                err.println("porelo: " + clash);
                err.flush();
                return 64;
            }
            if (!context.vault().exists()) {
                err.println(
                        "porelo: there is no vault to keep the login in; 'porelo vault init' makes"
                                + " one");
                err.flush();
                return 69;
            }
            way = context.openerAsking(true, err).orElse(null);
            if (way == null) {
                err.println(
                        "porelo: the vault is shut, so the login could not be kept; 'porelo vault"
                                + " unlock' opens it");
                err.flush();
                return 69;
            }
        }
        if (way != null && intoVault != null && homeserver != null) {
            // Asked before the account is made or reset: a store that would be refused leaves none.
            try {
                new CredentialDeclarations(context, (asked, value) -> null)
                        .store(record(intoVault, homeserver, person), "dry-run-secret", true);
            } catch (CredentialException | java.io.IOException | VaultException ex) {
                err.println(
                        "porelo: the login could not be kept, so no account is made: "
                                + ex.getMessage());
                err.flush();
                return 64;
            }
        }
        final Map<?, ?> said;
        try {
            said =
                    new TaskConversations(context)
                            .join(context, project, person, reset, intoVault != null, display);
        } catch (TransportLifecycle.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ex.vaultShut() ? ex.code() : ex.code() == 17 ? 1 : 69;
        }
        if (way != null && intoVault != null && homeserver != null) {
            return keep(said, intoVault, homeserver, out, err);
        }
        // Shown once, never kept: the transport's own words, which carry the password.
        out.println(
                said.get("shown") instanceof String shown && !shown.isBlank()
                        ? shown.strip()
                        : "joined    " + person);
        out.flush();
        return 0;
    }

    /**
     * Keeps the one token the transport answered as a credential of the person at the
     * conversation's homeserver, read and send, whose account is the one the join made and which
     * the homeserver's answer to the join confirms. Says only that it did: neither the token nor
     * any password reaches a stream.
     */
    private int keep(
            final Map<?, ?> said,
            final String id,
            final Credential.Instance homeserver,
            final PrintWriter out,
            final PrintWriter err) {
        final String token =
                said.get("secrets") instanceof Map<?, ?> secrets
                                && secrets.size() == 1
                                && secrets.values().iterator().next() instanceof String value
                                && !value.isBlank()
                        ? value
                        : null;
        if (token == null) {
            err.println(
                    "porelo: the transport made the account but answered no single token, so"
                            + " nothing was kept; 'porelo talk join --reset' asks again");
            err.flush();
            return 69;
        }
        final String user =
                said.get("login") instanceof Map<?, ?> made && made.get("user") != null
                        ? String.valueOf(made.get("user"))
                        : null;
        if (user != null && !plain(user, MOST_LOGIN)) {
            err.println(
                    "porelo: the transport made the account but named one that cannot be kept, so"
                            + " nothing was kept; 'porelo talk join --reset' asks again");
            err.flush();
            return 69;
        }
        try {
            // The homeserver's answer to the join confirms the account it names; with none, the
            // person's own login stands unconfirmed.
            final Credential.Account named =
                    user == null ? null : new Credential.Account(null, user);
            final CredentialDeclarations.Stored stored =
                    new CredentialDeclarations(context, (asked, value) -> named)
                            .store(
                                    record(id, homeserver, user == null ? person : user),
                                    token,
                                    false);
            if (!stored.recorded()) {
                err.println("porelo: the login could not be kept: " + stored.detail());
                err.flush();
                return 69;
            }
        } catch (CredentialException | java.io.IOException | VaultException ex) {
            err.println("porelo: the login could not be kept: " + ex.getMessage());
            err.flush();
            return 69;
        }
        // The room acts by its id, so the agent learns it here, where no secret is.
        final String room =
                said.get("login") instanceof Map<?, ?> made
                                && made.get("room") instanceof String id2
                                && plain(id2, MOST_LOGIN)
                        ? " in " + id2
                        : "";
        out.println("joined    " + person + room + ", login kept as the credential '" + id + "'");
        out.flush();
        return 0;
    }

    /** The record the invitation's token is kept as. */
    private static Credential record(
            final String id, final Credential.Instance homeserver, final String login) {
        return new Credential(
                id,
                homeserver,
                new Credential.Scope(
                        CredentialAdapters.CHAT,
                        List.of(CredentialAdapters.READ, CredentialAdapters.SEND)),
                NeedCredentials.PERSON,
                new Credential.Account(null, login),
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    /** Says whether a name a transport gave is one line of visible text of bounded length. */
    private static boolean plain(final String text, final int most) {
        return !text.isBlank()
                && text.length() <= most
                && text.chars().noneMatch(Character::isWhitespace)
                && text.chars().noneMatch(Character::isISOControl);
    }

    /**
     * Says why an id that a record already holds cannot be taken for this invitation, or {@code
     * null} when it is free or holds the same instance and scope.
     */
    private @Nullable String clash(final String id, final Credential.Instance homeserver) {
        final Credential held;
        try {
            held =
                    context.credentialRegistry().all().stream()
                            .filter(each -> each.id().equals(id))
                            .findFirst()
                            .orElse(null);
        } catch (CredentialException ex) {
            return "the credentials cannot be read: " + ex.getMessage();
        }
        if (held == null) {
            return null;
        }
        final Credential mine = record(id, homeserver, person);
        return held.instance().equals(mine.instance())
                        && java.util.Objects.equals(held.exception(), mine.exception())
                        && held.holder().equals(mine.holder())
                ? null
                : "'" + id + "' is a credential of another instance or scope; name a new id";
    }

    static boolean noConversation(Project project, PrintWriter err) {
        if (!project.mail().conversations().isEmpty()) {
            return false;
        }
        err.println(
                "porelo: '"
                        + project.name()
                        + "' has no conversation: no peer is reached through a transport's '<scheme>:' address");
        err.flush();
        return true;
    }
}
