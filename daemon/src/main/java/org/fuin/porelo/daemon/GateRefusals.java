package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.gate.review.ReviewError;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * The errors the gate's methods answer with, each spelled in one place from what the gate's code
 * refused.
 */
final class GateRefusals {

    private GateRefusals() {}

    /**
     * Returns the contract's MovedSinceReview, the one spelling of it in the daemon.
     *
     * @param name The push.
     * @param reviewed The commit the caller reviewed, or "" when unknown.
     * @param now The commit the push waits at now, or "" when unknown.
     * @return The error.
     */
    static VarlinkException moved(final String name, final String reviewed, final String now) {
        return new VarlinkException(
                INTERFACE + "." + ReviewError.MOVED_SINCE_REVIEW.wireName(),
                Map.of("name", name, "reviewed", reviewed, "now", now));
    }

    /**
     * An approval that names no commit.
     *
     * @param name The push.
     * @param waiting The commit that waits now and could be forwarded.
     * @return {@code CommitNotNamed}.
     */
    static VarlinkException commitNotNamed(final String name, final String waiting) {
        return new VarlinkException(
                INTERFACE + ".CommitNotNamed", Map.of("name", name, "waiting", waiting));
    }

    /**
     * A push the forge or the upstream refused, with what it said.
     *
     * @param ex The refusal.
     * @return {@code PushRefused} with its details.
     */
    static VarlinkException pushRefused(final org.fuin.porelo.app.model.PushRefused ex) {
        return new VarlinkException(INTERFACE + ".PushRefused", ex.details());
    }

    /**
     * An approval some of the task's source repositories did not get.
     *
     * @param name The push.
     * @param ex The refusal.
     * @return {@code SourcePushRefused} with what each source got.
     */
    static VarlinkException sourcesNotReleased(
            final String name, final org.fuin.porelo.app.gate.SourcesNotReleased ex) {
        return new VarlinkException(
                INTERFACE + ".SourcePushRefused",
                Map.of(
                        "name",
                        name,
                        "sources",
                        ex.sources().stream()
                                .map(org.fuin.porelo.app.model.SourceReleases.Push::asMap)
                                .toList()));
    }

    /**
     * A branch that holds work the approved commit did not grow from.
     *
     * @param ex The refusal.
     * @return {@code BranchExists} naming the branch and its head.
     */
    static VarlinkException branchExists(final org.fuin.porelo.gate.GateException.BranchExists ex) {
        return new VarlinkException(
                INTERFACE + ".BranchExists", Map.of("branch", ex.branch(), "at", ex.at()));
    }

    /**
     * A branch the project's pattern does not accept.
     *
     * @param ex The refusal.
     * @return {@code BranchRefused} naming the branch and the pattern.
     */
    static VarlinkException branchRefused(
            final org.fuin.porelo.app.gate.ApprovalBranch.Refused ex) {
        return new VarlinkException(
                INTERFACE + ".BranchRefused",
                Map.of("branch", ex.branch(), "pattern", ex.pattern()));
    }

    /**
     * A push whose branch is neither named nor known.
     *
     * @param name The push.
     * @return {@code BranchRequired} naming it.
     */
    static VarlinkException branchRequired(final String name) {
        return new VarlinkException(INTERFACE + ".BranchRequired", Map.of("name", name));
    }

    /**
     * A rejection of work the upstream already holds, without force.
     *
     * @param name The push.
     * @return {@code AlreadyUpstream} naming it.
     */
    static VarlinkException alreadyUpstream(final String name) {
        return new VarlinkException(INTERFACE + ".AlreadyUpstream", Map.of("name", name));
    }

    /**
     * A reject whose reviewed commit no longer waits under the name: nothing was discarded,
     * recorded or told.
     *
     * @param name The push.
     * @param ex The refusal.
     * @return {@code NewerPushWaits}, with what waits now when anything does.
     */
    static VarlinkException newerPushWaits(
            final String name, final org.fuin.porelo.gate.GateException.NewerPushWaits ex) {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", name);
        details.put("reviewed", ex.reviewed());
        final String now = ex.now();
        if (now != null) {
            details.put("now", now);
        }
        return new VarlinkException(INTERFACE + ".NewerPushWaits", details);
    }

    /**
     * A bundle larger than a reply may be.
     *
     * @param bytes What it would take.
     * @return {@code BundleTooLarge} with its size and the limit.
     */
    static VarlinkException bundleTooLarge(final long bytes) {
        return new VarlinkException(
                INTERFACE + ".BundleTooLarge",
                Map.of("bytes", bytes, "limit", org.fuin.porelo.gate.GitGate.BUNDLE_LIMIT));
    }

    /**
     * A refusal said in the gate's own words.
     *
     * @param message The words.
     * @return {@code Failed} with them.
     */
    static VarlinkException failed(final String message) {
        return new VarlinkException(INTERFACE + ".Failed", Map.of("message", message));
    }

    /**
     * Says a refused gathered push as the contract's error of its kind, with the fields it carries;
     * a field the refusal does not name reads as empty.
     *
     * @param ex The refusal.
     * @return The error.
     * @throws IllegalStateException For a central token refusal that names no need, or a shut
     *     vault's that names no unlock route.
     */
    static VarlinkException gathered(final org.fuin.porelo.app.vault.HostGatherRefusal ex) {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("repository", "");
        details.put("pushed", List.of());
        details.put("upToDate", List.of());
        details.put("reason", "transfer");
        details.put("branch", "");
        details.put("storeCommand", List.of());
        details.putAll(ex.details());
        return switch (ex.kind()) {
            case VAULT_SHUT -> {
                final org.fuin.porelo.app.vault.HostGatherRefusal.Unlock unlock = ex.unlock();
                if (unlock == null) {
                    throw new IllegalStateException("a shut vault's refusal names no unlock route");
                }
                final Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("unlock", unlock.word());
                fields.put("unlockCommand", unlock.command());
                yield new VarlinkException(INTERFACE + ".CentralVaultShut", fields);
            }
            case MISSING_CENTRAL_TOKEN -> {
                needIn(details);
                final Map<String, Object> fields = fields(details, "need", "storeCommand");
                if (details.containsKey("credential")) {
                    fields.put("credential", details.get("credential"));
                }
                yield new VarlinkException(INTERFACE + ".MissingCentralToken", fields);
            }
            case CENTRAL_TOKEN_REFUSED -> {
                needIn(details);
                final Map<String, Object> fields =
                        fields(details, "need", "storeCommand", "repository", "pushed", "upToDate");
                for (final String name : List.of("credential", "forge", "status")) {
                    if (details.containsKey(name)) {
                        fields.put(name, details.get(name));
                    }
                }
                yield new VarlinkException(INTERFACE + ".CentralTokenRefused", fields);
            }
            case NOTHING_TO_PUSH ->
                    new VarlinkException(
                            INTERFACE + ".NothingToPush", fields(details, "pushed", "upToDate"));
            case HOST_TOKEN -> {
                // Only the busy lock is said as such; any other reason is the issuer's.
                if (!"busy".equals(details.get("reason"))) {
                    details.put("reason", "issuer");
                }
                details.put("storeCommand", List.of("porelo", "host", "forge-token", "--if-forge"));
                yield new VarlinkException(
                        INTERFACE + ".HostPushTokenUnavailable",
                        fields(details, "reason", "storeCommand"));
            }
            case PUSH ->
                    new VarlinkException(
                            INTERFACE + ".CentralPushRefused",
                            fields(
                                    details,
                                    "repository",
                                    "reason",
                                    "branch",
                                    "pushed",
                                    "upToDate"));
            case CANCELLED ->
                    new VarlinkException(
                            INTERFACE + ".CentralPushUncertain",
                            fields(details, "repository", "pushed", "upToDate"));
            case HOST -> {
                details.put("code", ex.code());
                yield new VarlinkException(
                        INTERFACE + ".HostPushRefused",
                        fields(details, "reason", "code", "repository", "pushed", "upToDate"));
            }
        };
    }

    /**
     * A gathered push that failed in a way no refusal names, said without its message, which may
     * hold a child process's secret.
     *
     * @return {@code HostPushRefused} as {@code unexpected}.
     */
    static VarlinkException gatheredUnexpectedly() {
        return new VarlinkException(
                INTERFACE + ".HostPushRefused",
                Map.of(
                        "reason",
                        "unexpected",
                        "code",
                        70,
                        "repository",
                        "",
                        "pushed",
                        List.of(),
                        "upToDate",
                        List.of()));
    }

    /** The need a central refusal states, as the contract's Need; its absence is a defect. */
    private static void needIn(final Map<String, Object> details) {
        if (!(details.get("need") instanceof Map<?, ?> need) || need.isEmpty()) {
            throw new IllegalStateException("a central token refusal names no need");
        }
    }

    private static Map<String, Object> fields(
            final Map<String, Object> details, final String... names) {
        final Map<String, Object> selected = new LinkedHashMap<>();
        for (final String name : names) {
            selected.put(name, details.getOrDefault(name, ""));
        }
        return selected;
    }
}
