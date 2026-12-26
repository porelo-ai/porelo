package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.jspecify.annotations.Nullable;

/**
 * A credential missing for something beside the agent, and the action this machine offers.
 *
 * @param purpose What the credential is for; clients show unknown values as they come.
 * @param credential The id of the credential that was found or that the project names, whose value
 *     this machine lacks; {@code null} when no credential answers the need.
 * @param need What is needed: the instance, the service and function and the holder.
 * @param forge The adapter that reads the builds, by the name {@code builds.adapter} gives it.
 * @param storeCommand What to run on this machine, reading nothing on standard input.
 * @param afterStore Whether to ask again or restart; clients show unknown values as they come.
 */
public record MissingCredential(
        String purpose,
        @Nullable String credential,
        CredentialNeed need,
        String forge,
        List<String> storeCommand,
        String afterStore) {

    /** Keeps the command immutable. */
    public MissingCredential {
        storeCommand = List.copyOf(storeCommand);
    }

    /**
     * Returns the remedy for missing builds credentials: the host's own command for the person's
     * token at the forge it keeps, and a declaration of a credential for any other instance.
     *
     * @param need What reading the builds needs.
     * @param named The id the project file names, or {@code null}.
     * @param found The credential that answers the need and whose value is missing, or {@code null}
     *     when none answers it.
     * @param forge The adapter reading the builds.
     * @param afterStore Whether to ask again or restart.
     * @param hostPerson Whether the host's own command makes the person's token.
     * @return What is missing.
     */
    public static MissingCredential builds(
            final CredentialNeed need,
            final @Nullable String named,
            final @Nullable Credential found,
            final String forge,
            final String afterStore,
            final boolean hostPerson) {
        final String id = found != null ? found.id() : named;
        final List<String> command =
                hostPerson
                        ? List.of("porelo", "host", "forge-token")
                        : declaration(wholeInstance(need), found, named);
        return new MissingCredential("builds", id, need, forge, command, afterStore);
    }

    /** One credential for the instance is proposed, not one for each repository. */
    private static CredentialNeed wholeInstance(final CredentialNeed need) {
        return new CredentialNeed(
                new Credential.Instance(need.instance().adapter(), need.instance().address(), null),
                need.service(),
                need.function(),
                need.holder(),
                need.account(),
                need.kind());
    }

    /**
     * Returns the command that declares the credential a need lacks and reads its secret on
     * standard input: the found record's own, else a new record for the need.
     *
     * @param need What is needed.
     * @param found The credential that answers it and whose value is missing, or {@code null}.
     * @param named The id to give a new record, or {@code null} for one named after the instance.
     * @return The command's arguments; none is a secret.
     */
    public static List<String> declaration(
            final CredentialNeed need,
            final @Nullable Credential found,
            final @Nullable String named) {
        return CredentialWords.storeArgumentsFor(found != null ? found : proposed(need, named));
    }

    /** The record a person declares for a need nothing answers, with an id of the instance's. */
    private static Credential proposed(final CredentialNeed need, final @Nullable String named) {
        final String host =
                String.valueOf(java.net.URI.create(need.instance().address()).getAuthority());
        final String suggested =
                (need.instance().adapter() + "-" + host)
                        .toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("[^a-z0-9]+", "-")
                        .replaceAll("-+$", "");
        return new Credential(
                named != null ? named : suggested,
                need.instance(),
                null,
                need.holder(),
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    /**
     * Says what is missing in one sentence: the instance, the service and function and the holder
     * that need it, and the credential that was found where one was.
     *
     * @return The words; they hold no secret.
     */
    public String words() {
        return "no value is held for "
                + need.words()
                + (credential == null ? "" : " (credential '" + credential + "')");
    }

    /** Returns the fields agreed on the wire, including its reserved word. */
    public Map<String, Object> asMap() {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("for", purpose);
        if (credential != null) {
            fields.put("credential", credential);
        }
        fields.put("need", NeedMaps.asMap(need));
        fields.put("forge", forge);
        fields.put("storeCommand", storeCommand);
        fields.put("afterStore", afterStore);
        return fields;
    }

    /** A record that names no need is not one a sentence can be made of. */
    static @Nullable MissingCredential read(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> map)
                || !(map.get("for") instanceof String purpose)
                || !(map.get("storeCommand") instanceof List<?> command)
                || !command.stream().allMatch(String.class::isInstance)
                || !(map.get("afterStore") instanceof String afterStore)) {
            return null;
        }
        final CredentialNeed need = NeedMaps.read(map.get("need"));
        if (need == null) {
            return null;
        }
        return new MissingCredential(
                purpose,
                Optional.ofNullable(map.get("credential"))
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .orElse(null),
                need,
                map.get("forge") instanceof String forge ? forge : "",
                command.stream().map(String.class::cast).toList(),
                afterStore);
    }
}
