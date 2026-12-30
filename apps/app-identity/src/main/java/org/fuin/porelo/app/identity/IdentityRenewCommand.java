package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.vault.AgentKey;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Gives the person's card a new term with the same key, signed through the agent, kept as an
 * operation first and filed through the organization's store. A card past its end may be renewed
 * too: the key is still the person's, and otherwise an ended card would be a locked door.
 */
@Command(
        name = "renew",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Renews your card with its key and files it in the organization.")
public class IdentityRenewCommand implements Callable<Integer>, AccountContext.Aware {

    @Option(
            names = "--base",
            paramLabel = "REVISION",
            description = "The organization's revision it is made against.")
    private @Nullable String base;

    @Option(
            names = "--id",
            paramLabel = "ID",
            description = "Names the change; the same id again answers the same change.")
    private @Nullable String id;

    @Option(names = "--json", description = "Answers the change as JSON.")
    private boolean json;

    @Spec private CommandSpec spec;

    private @Nullable AccountContext context;

    /** Replaced by a test, which has no forge to ask. */
    IdentityOrganization.Opener opener = IdentityOrganization.REAL;

    @Mixin final GivenToken given = new GivenToken();

    @Override
    public void setContext(final AccountContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws IOException {
        final AccountContext machine =
                java.util.Objects.requireNonNull(context, "picocli's factory sets the context");
        try {
            IdentityChange.checkId(id);
            final IdentityOperation again =
                    IdentityChange.kept(machine, id, IdentityOperation.RENEW);
            if (again != null && again.done()) {
                answer(IdentityChange.finished(machine, again), true);
                return 0;
            }
            final IdentityChange change = new IdentityChange(machine);
            final PersonCard held = change.card();
            // A renewal begun for an organization is filed there; a new one needs none.
            final IdentityOrganization.Reading organization =
                    again != null
                            ? IdentityOrganization.required(machine, opener, given)
                            : IdentityOrganization.requiredIfAny(machine, opener, given);
            if (organization == null) {
                final boolean made =
                        id != null
                                && new IdentityStore(machine)
                                        .madeUnderId(IdentityChange.RENEWED + id);
                answer(here(made ? cardText(held) : renewedHere(machine, change, held)), made);
                return 0;
            }
            if (again != null) {
                final IdentityChange.Filed filed =
                        change.file(organization, again, base, change.socket());
                answer(filed.operation(), filed.again());
                return 0;
            }
            final PersonCard card = change.renewedElsewhere(held, organization);
            if (change.revoked(card.key(), organization)) {
                throw IdentityChange.revokedRefusal(
                        "the card's key "
                                + card.fingerprint()
                                + " is revoked; replace it with identity revoke --lost",
                        organization);
            }
            refuseAChangedKey(organization, card);
            final String socket = change.socket();
            final AgentKey own = IdentityChange.servedKey(machine, card.fingerprint(), socket);
            change.refuseWhatReached(organization, card.login(), id);
            final String text =
                    IdentityChange.signed(
                            card.login(),
                            card.name(),
                            card.email(),
                            own,
                            IdentityChange.today(),
                            machine.account().cardDays(),
                            null);
            change.replaceWhatReachedNowhere(organization, card.login(), id);
            final IdentityChange.Begun begun =
                    change.begin(
                            id,
                            new IdentityOperation(
                                    "",
                                    IdentityOperation.RENEW,
                                    card.fingerprint(),
                                    card.fingerprint(),
                                    text,
                                    false,
                                    null,
                                    false,
                                    false));
            final IdentityChange.Filed filed =
                    change.file(organization, begun.operation(), base, socket);
            answer(filed.operation(), filed.again());
            return 0;
        } catch (IdentityChange.Refused ex) {
            return IdentityChange.refuse(spec, json, ex);
        } catch (IOException | CardException ex) {
            return IdentityChange.refuse(
                    spec,
                    json,
                    new IdentityChange.Refused(66, null, String.valueOf(ex.getMessage())));
        }
    }

    /**
     * Renews the card where no organization holds one: a card of the same person and key takes its
     * place here, and there is nothing to file it in.
     */
    private String renewedHere(
            final AccountContext machine, final IdentityChange change, final PersonCard held)
            throws IdentityChange.Refused, IOException {
        if (change.revoked(held.key(), null)) {
            throw new IdentityChange.Refused(
                    65,
                    "revoked",
                    "the card's key " + held.fingerprint() + " is revoked on this machine");
        }
        final AgentKey own = IdentityChange.servedKey(machine, held.fingerprint(), change.socket());
        final String text =
                IdentityChange.signed(
                        held.login(),
                        held.name(),
                        held.email(),
                        own,
                        IdentityChange.today(),
                        machine.account().cardDays(),
                        null);
        change.keepRenewed(held, text, id);
        return text;
    }

    /** What is answered of a card renewed here: no operation is kept, since nothing is filed. */
    private IdentityOperation here(final String card) {
        final String fingerprint = PersonCard.read(card, "the card").fingerprint();
        return new IdentityOperation(
                id == null ? "" : id,
                IdentityOperation.RENEW,
                fingerprint,
                fingerprint,
                card,
                true,
                null,
                true,
                false);
    }

    private static String cardText(final PersonCard card) {
        return card.body() + String.join("", card.signatures());
    }

    /** Before anything is signed or noted: the store would refuse a card of the earlier key. */
    private static void refuseAChangedKey(
            final IdentityOrganization.Reading organization, final PersonCard card)
            throws IdentityChange.Refused {
        final OrganizationQuestions.Person now =
                IdentityFacts.keyChanged(organization, card).orElse(null);
        if (now != null) {
            final Map<String, @Nullable Object> more = new LinkedHashMap<>();
            more.put("revision", organization.revision());
            more.put("fingerprint", now.fingerprint());
            throw new IdentityChange.Refused(
                    65,
                    "key-changed",
                    "your key was changed on another computer: the organization has the key "
                            + now.fingerprint()
                            + " for "
                            + card.login()
                            + ", and the card kept here is of the earlier key "
                            + card.fingerprint()
                            + ". Nothing was signed",
                    more);
        }
    }

    private void answer(final IdentityOperation operation, final boolean again) {
        final String expires =
                PersonCard.read(operation.card(), "the operation's card").expires().toString();
        final Map<String, @Nullable Object> answer = operation.answer(again);
        answer.remove("predecessor");
        answer.put("id", operation.id().isEmpty() ? null : operation.id());
        answer.put("expires", expires);
        IdentityChange.print(
                spec,
                json,
                answer,
                List.of(
                        "renew "
                                + (operation.id().isEmpty() ? "" : operation.id() + ": ")
                                + "valid until "
                                + expires,
                        operation.revision() == null
                                ? "the card is kept here; this machine has no organization"
                                : "organization at " + operation.revision()),
                null);
    }
}
