package org.fuin.porelo.app.account;

import java.nio.file.Path;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.wire.RootOwnedFile;

/** Says where a token for a review or a build reader may be lent on this machine. */
public final class HostForgeReviewLending {

    private HostForgeReviewLending() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns what holds the destination of each call of a forge reader, and of a review head's
     * fetch, on this machine. The public API and https hold nothing; plain http requires the
     * installed forge's lock and its root-owned port file.
     *
     * @param context The machine.
     * @return The lending check for every call that lends a token.
     */
    public static Lending forReview(final AccountContext context) {
        return forReview(
                context.paths().hostDirectory().resolve("forge.conf"),
                org.fuin.porelo.core.feature.FeatureLocks.system(),
                path ->
                        java.nio.file.Files.readAttributes(
                                path, "unix:uid,mode", java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    /** The same check with the machine's files and file attributes supplied by a local test. */
    static Lending forReview(
            final Path forgeConf,
            final org.fuin.porelo.core.feature.FeatureLocks locks,
            final RootOwnedFile.Attributes attributes) {
        return address -> heldForReview(address, forgeConf, locks, attributes);
    }

    private static Lending.Held heldForReview(
            final String address,
            final Path forgeConf,
            final org.fuin.porelo.core.feature.FeatureLocks locks,
            final RootOwnedFile.Attributes attributes) {
        if (address.isEmpty()
                || ReviewAddress.origin(address) != null && !ReviewAddress.isLoopback(address)) {
            return () -> {};
        }
        if (!ReviewAddress.isLoopback(address)) throw addressRefused(address);
        final org.fuin.porelo.core.feature.FeatureLocks.RequestOutcome outcome;
        try {
            outcome = locks.forRequest(org.fuin.porelo.core.feature.Features.FORGE);
        } catch (java.io.IOException ex) {
            throw new LendingRefused(
                    "whether this host's forge is being taken out cannot be checked: "
                            + ex.getMessage(),
                    69);
        }
        final AutoCloseable held =
                switch (outcome) {
                    case org.fuin.porelo.core.feature.FeatureLocks.ForRequest request ->
                            request.lock();
                    case org.fuin.porelo.core.feature.FeatureLocks.NotInstalled _ ->
                            throw addressRefused(address);
                    case org.fuin.porelo.core.feature.FeatureLocks.BeingTakenOut _ ->
                            throw new LendingRefused(
                                    "this host's forge is being taken out, so no token of it is"
                                            + " lent; try again once that removal has ended",
                                    75);
                };
        try {
            // Hold first: removal cannot replace the port between this reading and the call.
            final HostForgeSettings settings = HostForgeSettings.read(forgeConf, attributes);
            if (settings == null
                    || !settings.validPort()
                    || !("http://127.0.0.1:" + settings.port())
                            .equals(ReviewAddress.origin(address))) {
                throw addressRefused(address);
            }
            return () -> letGo(held);
        } catch (RuntimeException | Error ex) {
            letGo(held);
            throw ex;
        }
    }

    private static LendingRefused addressRefused(final String address) {
        return new LendingRefused(
                "no token is lent to "
                        + withoutUserInformation(address)
                        + ": over plain http only this host's own forge, at the port its"
                        + " forge file names, is lent one",
                77);
    }

    /**
     * Returns an address as its words may show it: whatever stands before the last {@code @} of its
     * authority, a name and a password among it, is left out.
     */
    private static String withoutUserInformation(final String address) {
        final int colon = address.indexOf(':');
        if (colon < 0) {
            return address;
        }
        int start = colon + 1;
        while (start < address.length() && address.charAt(start) == '/') {
            start++;
        }
        int end = address.length();
        for (final char stop : new char[] {'/', '?', '#'}) {
            final int at = address.indexOf(stop, start);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        final int at = address.lastIndexOf('@', end - 1);
        return at < start ? address : address.substring(0, start) + address.substring(at + 1);
    }

    /** Lets a held forge go; closing the descriptor lets the lock go whatever it says. */
    public static void letGo(final AutoCloseable held) {
        try {
            held.close();
        } catch (final Exception ex) {
            // The descriptor is closed: the kernel let the lock go.
        }
    }
}
