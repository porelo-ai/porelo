package org.fuin.porelo.wire.adapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What only a forge's adapter knows of its forge, which Porelo shows and uses without knowing the
 * forge.
 *
 * @param ciPaths Where CI definitions sit; empty for none. An entry ending in "/" is a directory
 *     from the repository's root, any other entry a file name matched in every directory.
 * @param apiAliases Web hosts and the API hosts answering for them; empty for none.
 * @param revocationHints Where a token is revoked; {@code null} for none.
 * @param keySettingsPage The path below the forge's address of its SSH key page; {@code null} for
 *     none.
 * @param knownHosts Hosts beyond the git addresses, with their labels; empty for none.
 */
public record ForgeFacts(
        List<String> ciPaths,
        List<ApiAlias> apiAliases,
        @Nullable RevocationHints revocationHints,
        @Nullable String keySettingsPage,
        List<KnownHost> knownHosts) {

    /** No fact declared. */
    public static final ForgeFacts NONE =
            new ForgeFacts(List.of(), List.of(), null, null, List.of());

    private static final int MOST_CI_PATHS = 64;
    private static final int MOST_PATH = 256;
    private static final int MOST_ALIASES = 16;
    private static final int MOST_PREFIXES = 16;
    private static final int MOST_PHRASE = 200;
    private static final int MOST_KNOWN_HOSTS = 32;
    private static final int MOST_HOST = 253;
    private static final int MOST_LABEL = 64;

    /** A lower-case DNS name of at least two labels. */
    private static final Pattern HOST =
            Pattern.compile(
                    "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+");

    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9_-]{1,16}");
    private static final Pattern WHITESPACE_OR_CONTROL =
            Pattern.compile("[\\s\\p{Z}\\p{Cc}\\p{Cf}]");
    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}\\p{Cf}]");

    /**
     * Copies the lists.
     *
     * @param ciPaths The CI paths.
     * @param apiAliases The API aliases.
     * @param revocationHints The revocation hints, or {@code null}.
     * @param keySettingsPage The key settings page, or {@code null}.
     * @param knownHosts The known hosts.
     */
    public ForgeFacts {
        ciPaths = List.copyOf(ciPaths);
        apiAliases = List.copyOf(apiAliases);
        knownHosts = List.copyOf(knownHosts);
    }

    /**
     * Tells whether no fact is declared.
     *
     * @return Whether this holds nothing.
     */
    public boolean isNone() {
        return ciPaths.isEmpty()
                && apiAliases.isEmpty()
                && revocationHints == null
                && keySettingsPage == null
                && knownHosts.isEmpty();
    }

    /**
     * A web host and the API host that answers for it.
     *
     * @param web The web host, a lower-case DNS name.
     * @param api The API host, a lower-case DNS name other than {@code web}.
     */
    public record ApiAlias(String web, String api) {

        /**
         * Requires both hosts.
         *
         * @param web The web host.
         * @param api The API host.
         */
        public ApiAlias {
            Objects.requireNonNull(web, "web");
            Objects.requireNonNull(api, "api");
        }
    }

    /**
     * Where a person revokes a token this forge issued.
     *
     * @param byClientPrefix The phrase for a client id starting with each key; empty for none.
     * @param fallback The phrase for any other client id (on the wire: {@code default}); {@code
     *     null} for none.
     */
    public record RevocationHints(Map<String, String> byClientPrefix, @Nullable String fallback) {

        /**
         * Copies the map, keeping its order.
         *
         * @param byClientPrefix The phrases by prefix.
         * @param fallback The phrase for any other client id, or {@code null}.
         */
        public RevocationHints {
            byClientPrefix = Collections.unmodifiableMap(new LinkedHashMap<>(byClientPrefix));
        }

        /**
         * Chooses the phrase for a client id.
         *
         * @param clientId The client id, or {@code null} when none is known.
         * @return The longest matching prefix's phrase, else the fallback, else empty.
         */
        public Optional<String> phrase(final @Nullable String clientId) {
            String chosen = null;
            int length = -1;
            if (clientId != null) {
                for (final Map.Entry<String, String> entry : byClientPrefix.entrySet()) {
                    if (clientId.startsWith(entry.getKey()) && entry.getKey().length() > length) {
                        chosen = entry.getValue();
                        length = entry.getKey().length();
                    }
                }
            }
            return Optional.ofNullable(chosen != null ? chosen : fallback);
        }
    }

    /**
     * A host of the forge beyond its git addresses and the label Porelo shows for it.
     *
     * @param host The host, a lower-case DNS name.
     * @param label The label, 1 to 64 characters.
     */
    public record KnownHost(String host, String label) {

        /**
         * Requires both parts.
         *
         * @param host The host.
         * @param label The label.
         */
        public KnownHost {
            Objects.requireNonNull(host, "host");
            Objects.requireNonNull(label, "label");
        }
    }

    /**
     * Checks the facts' shape.
     *
     * @param adapter The adapter's name, for the refusal.
     * @return These facts.
     * @throws AdapterRefused {@link AdapterRefused.Reason#DESCRIBE_MALFORMED}, naming the adapter
     *     and the member.
     */
    ForgeFacts checked(final String adapter) {
        checkCiPaths(adapter);
        checkAliases(adapter);
        checkRevocation(adapter);
        checkKeyPage(adapter);
        checkKnownHosts(adapter);
        return this;
    }

    private void checkCiPaths(final String adapter) {
        if (ciPaths.size() > MOST_CI_PATHS) {
            throw malformed(adapter, "ciPaths", "holds more than " + MOST_CI_PATHS + " entries");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final String path : ciPaths) {
            if (!seen.add(path)) {
                throw malformed(adapter, "ciPaths", "names an entry twice");
            }
            if (path.isEmpty()
                    || path.length() > MOST_PATH
                    || WHITESPACE_OR_CONTROL.matcher(path).find()
                    || path.indexOf('\\') >= 0
                    || path.startsWith("/")
                    || hasDotSegment(path)) {
                throw malformed(adapter, "ciPaths", "holds an entry that is no relative path");
            }
            if (!path.endsWith("/") && path.indexOf('/') >= 0) {
                throw malformed(adapter, "ciPaths", "holds a file name with a directory in it");
            }
        }
    }

    private void checkAliases(final String adapter) {
        if (apiAliases.size() > MOST_ALIASES) {
            throw malformed(adapter, "apiAliases", "holds more than " + MOST_ALIASES + " entries");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final ApiAlias alias : apiAliases) {
            if (!isHost(alias.web()) || !isHost(alias.api())) {
                throw malformed(adapter, "apiAliases", "holds a host that is no DNS name");
            }
            if (alias.web().equals(alias.api())) {
                throw malformed(adapter, "apiAliases", "holds an alias of a host to itself");
            }
            if (!seen.add(alias.web())) {
                throw malformed(adapter, "apiAliases", "names a web host twice");
            }
        }
    }

    private void checkRevocation(final String adapter) {
        if (revocationHints == null) {
            return;
        }
        if (revocationHints.byClientPrefix().isEmpty() && revocationHints.fallback() == null) {
            throw malformed(adapter, "revocationHints", "gives neither a prefix nor a default");
        }
        if (revocationHints.byClientPrefix().size() > MOST_PREFIXES) {
            throw malformed(
                    adapter, "revocationHints", "holds more than " + MOST_PREFIXES + " prefixes");
        }
        for (final Map.Entry<String, String> entry : revocationHints.byClientPrefix().entrySet()) {
            if (!PREFIX.matcher(entry.getKey()).matches()) {
                throw malformed(adapter, "revocationHints", "holds a prefix that is no prefix");
            }
            checkPhrase(adapter, entry.getValue());
        }
        if (revocationHints.fallback() != null) {
            checkPhrase(adapter, revocationHints.fallback());
        }
    }

    private static void checkPhrase(final String adapter, final String phrase) {
        if (phrase.isEmpty() || phrase.length() > MOST_PHRASE || CONTROL.matcher(phrase).find()) {
            throw malformed(adapter, "revocationHints", "holds a phrase that is not allowed");
        }
    }

    private void checkKeyPage(final String adapter) {
        final String page = keySettingsPage;
        if (page == null) {
            return;
        }
        if (page.isEmpty()
                || page.length() > MOST_PATH
                || page.startsWith("/")
                || SCHEME.matcher(page).find()
                || page.indexOf('?') >= 0
                || page.indexOf('#') >= 0
                || page.indexOf('\\') >= 0
                || WHITESPACE_OR_CONTROL.matcher(page).find()
                || hasDotSegment(page)) {
            throw malformed(adapter, "keySettingsPage", "is no relative path");
        }
    }

    private void checkKnownHosts(final String adapter) {
        if (knownHosts.size() > MOST_KNOWN_HOSTS) {
            throw malformed(
                    adapter, "knownHosts", "holds more than " + MOST_KNOWN_HOSTS + " entries");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final KnownHost known : knownHosts) {
            if (!isHost(known.host())) {
                throw malformed(adapter, "knownHosts", "holds a host that is no DNS name");
            }
            if (known.label().isEmpty()
                    || known.label().length() > MOST_LABEL
                    || CONTROL.matcher(known.label()).find()) {
                throw malformed(adapter, "knownHosts", "holds a label that is not allowed");
            }
            if (!seen.add(known.host())) {
                throw malformed(adapter, "knownHosts", "names a host twice");
            }
        }
    }

    private static boolean isHost(final String host) {
        return host.length() <= MOST_HOST && HOST.matcher(host).matches();
    }

    /** A path with a {@code .} or {@code ..} segment, or an empty one but a trailing slash's. */
    private static boolean hasDotSegment(final String path) {
        for (final String segment : path.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return true;
            }
        }
        return false;
    }

    private static AdapterRefused malformed(
            final String adapter, final String member, final String what) {
        return new AdapterRefused(
                AdapterRefused.Reason.DESCRIBE_MALFORMED,
                "The adapter " + adapter + " gives " + member + " that " + what);
    }

    /**
     * Returns the facts as the describe carries them: only the members declared.
     *
     * @return The members to add to the describe's answer.
     */
    Map<String, Object> asMap() {
        final Map<String, Object> answer = new LinkedHashMap<>();
        if (!ciPaths.isEmpty()) {
            answer.put("ciPaths", ciPaths);
        }
        if (!apiAliases.isEmpty()) {
            final List<Object> list = new ArrayList<>();
            for (final ApiAlias alias : apiAliases) {
                list.add(Map.of("web", alias.web(), "api", alias.api()));
            }
            answer.put("apiAliases", list);
        }
        if (revocationHints != null) {
            final Map<String, Object> hints = new LinkedHashMap<>();
            if (!revocationHints.byClientPrefix().isEmpty()) {
                hints.put("byClientPrefix", revocationHints.byClientPrefix());
            }
            if (revocationHints.fallback() != null) {
                hints.put("default", revocationHints.fallback());
            }
            answer.put("revocationHints", hints);
        }
        if (keySettingsPage != null) {
            answer.put("keySettingsPage", keySettingsPage);
        }
        if (!knownHosts.isEmpty()) {
            final List<Object> list = new ArrayList<>();
            for (final KnownHost known : knownHosts) {
                list.add(Map.of("host", known.host(), "label", known.label()));
            }
            answer.put("knownHosts", list);
        }
        return answer;
    }

    /**
     * Reads the facts of a describe answer; a member left out or null declares nothing, a misshapen
     * one is refused.
     *
     * @param answer The describe answer's members.
     * @param adapter The adapter's name, for the refusal.
     * @return The facts, checked for shape.
     * @throws AdapterRefused {@link AdapterRefused.Reason#DESCRIBE_MALFORMED}.
     */
    static ForgeFacts parse(final Map<?, ?> answer, final String adapter) {
        final List<String> ciPaths = new ArrayList<>();
        for (final Object each : optionalList(answer, "ciPaths", adapter)) {
            ciPaths.add(requireText(each, "ciPaths", adapter));
        }
        final List<ApiAlias> aliases = new ArrayList<>();
        for (final Object each : optionalList(answer, "apiAliases", adapter)) {
            final Map<?, ?> alias = requireMap(each, "apiAliases", adapter);
            aliases.add(
                    new ApiAlias(
                            requireText(alias.get("web"), "apiAliases", adapter),
                            requireText(alias.get("api"), "apiAliases", adapter)));
        }
        RevocationHints hints = null;
        final Object rawHints = answer.get("revocationHints");
        if (rawHints != null) {
            final Map<?, ?> given = requireMap(rawHints, "revocationHints", adapter);
            final Map<String, String> byPrefix = new LinkedHashMap<>();
            final Object rawPrefixes = given.get("byClientPrefix");
            if (rawPrefixes != null) {
                for (final Map.Entry<?, ?> entry :
                        requireMap(rawPrefixes, "revocationHints", adapter).entrySet()) {
                    byPrefix.put(
                            requireText(entry.getKey(), "revocationHints", adapter),
                            requireText(entry.getValue(), "revocationHints", adapter));
                }
            }
            final Object fallback = given.get("default");
            hints =
                    new RevocationHints(
                            byPrefix,
                            fallback == null
                                    ? null
                                    : requireText(fallback, "revocationHints", adapter));
        }
        final Object page = answer.get("keySettingsPage");
        final List<KnownHost> known = new ArrayList<>();
        for (final Object each : optionalList(answer, "knownHosts", adapter)) {
            final Map<?, ?> host = requireMap(each, "knownHosts", adapter);
            known.add(
                    new KnownHost(
                            requireText(host.get("host"), "knownHosts", adapter),
                            requireText(host.get("label"), "knownHosts", adapter)));
        }
        return new ForgeFacts(
                        ciPaths,
                        aliases,
                        hints,
                        page == null ? null : requireText(page, "keySettingsPage", adapter),
                        known)
                .checked(adapter);
    }

    private static List<?> optionalList(
            final Map<?, ?> answer, final String member, final String adapter) {
        final Object value = answer.get(member);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw malformed(adapter, member, "is no list");
        }
        return list;
    }

    private static Map<?, ?> requireMap(
            final @Nullable Object value, final String member, final String adapter) {
        if (!(value instanceof Map<?, ?> map)) {
            throw malformed(adapter, member, "holds an entry that is no object");
        }
        return map;
    }

    private static String requireText(
            final @Nullable Object value, final String member, final String adapter) {
        if (!(value instanceof String text)) {
            throw malformed(adapter, member, "holds a value that is no text");
        }
        return text;
    }
}
