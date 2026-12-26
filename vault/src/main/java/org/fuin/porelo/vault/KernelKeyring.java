package org.fuin.porelo.vault;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The Linux kernel keyring, used as a volatile unlock cache.
 *
 * <p>The passphrase is held by the kernel rather than by any file, so it survives between {@code
 * porelo} invocations - an operator unlocks once per login instead of once per command - and
 * disappears when the account's last session ends; with lingering on (as for a service started at
 * boot) the user's keyring outlives every session, so it disappears only when it is dropped, its
 * bound passes, or the machine restarts. Nothing is written to disk.
 *
 * <p><strong>It is the USER keyring, which is why a daemon finds it.</strong> Measured on
 * 2026-09-19: a passphrase cached by one ssh session is readable by a later ssh session and by a
 * systemd <em>user</em> unit - which is what the daemon is. An interface that opens a vault by
 * running the unlock in a terminal it then closes has therefore opened it for the daemon too. The
 * command used to say "for this session", which invited exactly the opposite conclusion.
 *
 * <p>The key is created in the <em>user</em> keyring and linked into the session keyring, which is
 * what makes it visible to later processes in the same session. Its permission mask is {@code
 * 0x3F2F0000}: all rights for the owner, none for anyone else.
 *
 * <p>Requires {@code libkeyutils}. Where it is absent every method reports unavailable rather than
 * failing, because a missing unlock cache is an inconvenience and not an error.
 */
public class KernelKeyring {

    /** The most bytes an entry may have to be read back. */
    public static final int MOST = 4096;

    /** Special serial for the calling user's keyring. */
    static final int KEY_SPEC_USER_KEYRING = -4;

    /**
     * The errno values that mean the key is not there to be had.
     *
     * <p>Absence, expiry and revocation are the same answer to an operator: there is nothing cached
     * and nothing to do about it. Every other failure means the search could not establish
     * anything, and reporting that as absence is the tool making a claim about a secret that it has
     * not checked. {@code --for} makes expiry ordinary rather than exotic - it is what the
     * recommended option produces half an hour later.
     */
    private static final int ENOKEY = 126;

    /** A key whose timeout has passed; a retry cannot change the verdict. */
    private static final int EKEYEXPIRED = 127;

    /** A key whose keyring was revoked, which is what {@code pam_keyinit} does at logout. */
    private static final int EKEYREVOKED = 128;

    /** A system call the kernel, or a seccomp profile in front of it, does not offer. */
    private static final int ENOSYS = 38;

    /** Special serial for the calling session's keyring. */
    static final int KEY_SPEC_SESSION_KEYRING = -3;

    /**
     * Where the passphrase is looked for, in order.
     *
     * <p><strong>The user keyring first, because that is where it was put.</strong> The session
     * keyring finds it only through a link, and {@code pam_keyinit} revokes a session keyring when
     * its login ends - so a process that outlives its login, such as a {@code vault serve} for a
     * long task, was searching a revoked keyring while the key sat untouched in {@code @u}.
     */
    private static final int[] SEARCHED = {KEY_SPEC_USER_KEYRING, KEY_SPEC_SESSION_KEYRING};

    /**
     * Owner may view, read, write, search, link and set attributes; nobody else may do anything.
     */
    static final int KEY_PERMISSIONS = 0x3F2F0000;

    /** Key type. A "user" key holds arbitrary bytes. */
    private static final String TYPE = "user";

    private static final Linker LINKER = Linker.nativeLinker();

    private static final MemoryLayout ERRNO_LAYOUT = Linker.Option.captureStateLayout();

    private static final VarHandle ERRNO_HANDLE =
            ERRNO_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("errno"));

    private static final Linker.Option CAPTURE = Linker.Option.captureCallState("errno");

    private static final @Nullable SymbolLookup KEYUTILS = load();

    private static @Nullable SymbolLookup load() {
        for (final String name : new String[] {"libkeyutils.so.1", "libkeyutils.so"}) {
            try {
                return SymbolLookup.libraryLookup(name, Arena.global());
            } catch (IllegalArgumentException | UnsatisfiedLinkError ex) {
                // Try the next name.
            }
        }
        return null;
    }

    private final String description;

    /**
     * Constructor.
     *
     * @param description Key description, which is how it is found again.
     */
    public KernelKeyring(String description) {
        this.description = description;
    }

    /**
     * Tells whether the kernel keyring can be used here.
     *
     * @return {@code true} if {@code libkeyutils} is present and the kernel answers it.
     */
    public static boolean available() {
        return UNAVAILABLE.isEmpty();
    }

    /**
     * Says why the kernel keyring cannot be used here.
     *
     * @return The reason as a sentence, or empty when it can be used.
     */
    public static String unavailable() {
        return UNAVAILABLE;
    }

    private static MethodHandle handle(
            String name, MemoryLayout returnType, MemoryLayout... arguments) {
        if (KEYUTILS == null) {
            throw new VaultException(
                    "libkeyutils is not installed, so the kernel keyring cannot be used");
        }
        return LINKER.downcallHandle(
                KEYUTILS.find(name)
                        .orElseThrow(
                                () ->
                                        new VaultException(
                                                "Symbol '" + name + "' not found in libkeyutils")),
                FunctionDescriptor.of(returnType, arguments),
                CAPTURE);
    }

    /**
     * Stores a passphrase in the keyring, replacing any previous one.
     *
     * @param passphrase What to store.
     * @throws VaultException If the keyring is unavailable or the kernel refuses.
     */
    public void store(char[] passphrase) {
        store(passphrase, null);
    }

    /**
     * Stores a passphrase in the keyring, replacing any previous one, and optionally bounds how
     * long the kernel keeps it.
     *
     * <p><strong>The kernel discards it, not Porelo.</strong> Nothing has to remember to, no timer
     * runs, and a process that dies leaves nothing behind that outlives its welcome. Without a
     * bound the passphrase lives until it is dropped ({@code porelo vault lock}) or until the
     * user's last session ends; with lingering on, the user's keyring outlives every session, so it
     * lives until it is dropped or the machine restarts. That is one behaviour and no choice - the
     * bound is the choice.
     *
     * @param passphrase What to store.
     * @param timeout How long the kernel should keep it, or {@code null} for no bound.
     * @throws VaultException If the keyring is unavailable or the kernel refuses.
     */
    public void store(
            char[] passphrase, java.time.@org.jspecify.annotations.Nullable Duration timeout) {
        store(passphrase, timeout, KEY_PERMISSIONS);
    }

    /**
     * Stores with these permissions; a mask the kernel refuses is how a test fails the second step.
     */
    void store(char[] passphrase, java.time.@Nullable Duration timeout, int permissions) {

        requireAvailable();
        final byte[] bytes = utf8(passphrase);

        try (Arena arena = Arena.ofConfined()) {

            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            MemorySegment payload = MemorySegment.NULL;
            try {
                final MethodHandle link =
                        handle(
                                "keyctl_link",
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT,
                                ValueLayout.JAVA_INT);
                final MethodHandle addKey =
                        handle(
                                "add_key",
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT);

                // Link the user keyring into the session keyring first, or a key added to the user
                // keyring is not findable from a later process in the same session.
                final long linked =
                        (long)
                                link.invokeExact(
                                        errno, KEY_SPEC_USER_KEYRING, KEY_SPEC_SESSION_KEYRING);
                if (linked == -1L) {
                    throw new VaultException(
                            "Cannot link the user keyring into the session keyring"
                                    + " (errno="
                                    + errorNumber(errno)
                                    + ")");
                }

                payload = arena.allocate(bytes.length);
                MemorySegment.copy(bytes, 0, payload, ValueLayout.JAVA_BYTE, 0, bytes.length);

                final int serial =
                        (int)
                                addKey.invokeExact(
                                        errno,
                                        arena.allocateFrom(TYPE),
                                        arena.allocateFrom(description),
                                        payload,
                                        (long) bytes.length,
                                        KEY_SPEC_USER_KEYRING);
                if (serial == -1) {
                    throw new VaultException(
                            "Cannot store the passphrase in the keyring"
                                    + " (errno="
                                    + errorNumber(errno)
                                    + ")");
                }

                try {
                    restrict(errno, serial, permissions, timeout);
                } catch (Throwable ex) {
                    // Unrestricted or unbounded, it must not stay behind a refused store.
                    throw withdrawn(ex, unlinked(errno, serial));
                }
            } finally {
                // The arena frees its memory but does not clear it; the next allocation could be
                // read back with the passphrase still in it.
                payload.fill((byte) 0);
            }

        } catch (VaultException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new VaultException("The kernel keyring call failed", ex);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static void restrict(
            MemorySegment errno, int serial, int permissions, java.time.@Nullable Duration timeout)
            throws Throwable {
        final MethodHandle setPermissions =
                handle(
                        "keyctl_setperm",
                        ValueLayout.JAVA_LONG,
                        ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT);
        if ((long) setPermissions.invokeExact(errno, serial, permissions) == -1L) {
            throw new VaultException(
                    "Cannot restrict the keyring entry (errno=" + errorNumber(errno) + ")");
        }
        if (timeout != null) {
            // Set last, on a key that is already stored and already restricted: a bound on a key
            // that failed to be locked down would be the wrong thing to get right. The kernel keeps
            // the expiry in whole seconds of the clock, so a bound of n seconds lasts from n-1 to
            // n: one second short at most, which no bound a person sets notices.
            final MethodHandle setTimeout =
                    handle(
                            "keyctl_set_timeout",
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT);
            final int seconds = (int) Math.max(1L, timeout.toSeconds());
            if ((long) setTimeout.invokeExact(errno, serial, seconds) == -1L) {
                throw new VaultException(
                        "Cannot bound how long the passphrase is kept (errno="
                                + errorNumber(errno)
                                + ")");
            }
        }
    }

    /** Removes an entry from the user keyring, telling whether the kernel did. */
    private static boolean unlinked(MemorySegment errno, int serial) {
        try {
            final MethodHandle unlink =
                    handle(
                            "keyctl_unlink",
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT);
            return (long) unlink.invokeExact(errno, serial, KEY_SPEC_USER_KEYRING) != -1L;
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * Says what a store refused after its entry was made leaves behind.
     *
     * @param cause Why it was refused.
     * @param removed Whether the entry was removed again.
     * @return The refusal, naming an entry that stayed.
     */
    static VaultException withdrawn(Throwable cause, boolean removed) {
        if (!removed) {
            return new VaultException(
                    cause.getMessage()
                            + "; the entry could not be removed again, so treat it as still cached",
                    cause);
        }
        return cause instanceof VaultException refused
                ? refused
                : new VaultException("The kernel keyring call failed", cause);
    }

    /**
     * Reads the passphrase back, if one is cached.
     *
     * @return The passphrase, or empty when nothing is cached or the keyring is unavailable.
     */
    public Optional<char[]> read() {

        if (!available()) {
            return Optional.empty();
        }

        try (Arena arena = Arena.ofConfined()) {

            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final MethodHandle search =
                    handle(
                            "keyctl_search",
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT);
            final MethodHandle read =
                    handle(
                            "keyctl_read",
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_LONG);

            long serial = -1L;
            for (final int keyring : SEARCHED) {
                serial =
                        (long)
                                search.invokeExact(
                                        errno,
                                        keyring,
                                        arena.allocateFrom(TYPE),
                                        arena.allocateFrom(description),
                                        0);
                if (serial != -1L) {
                    break;
                }
            }
            if (serial == -1L) {
                // Nothing cached is the ordinary case before the first unlock, and on this path
                // every other failure is harmless: the passphrase is asked for instead.
                return Optional.empty();
            }

            final MemorySegment buffer = arena.allocate(MOST);
            byte[] bytes = new byte[0];
            try {
                final long length =
                        (long) read.invokeExact(errno, (int) serial, buffer, (long) MOST);
                if (length <= 0L || length > MOST) {
                    return Optional.empty();
                }
                bytes = buffer.asSlice(0, length).toArray(ValueLayout.JAVA_BYTE);
                return Optional.of(chars(bytes));
            } finally {
                // The kernel fills it with the beginning of an entry too long to be read as well.
                buffer.fill((byte) 0);
                Arrays.fill(bytes, (byte) 0);
            }

        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    /**
     * Encodes a passphrase as UTF-8 without making a {@code String} of it, which nothing can clear;
     * the encoder's own buffer is cleared before it is let go.
     *
     * <p>That the copies are gone cannot be tested from here, since a cleared array and a collected
     * one look the same from outside; the tests hold the encoding to what a {@code String} would
     * give.
     *
     * @param passphrase The passphrase.
     * @return Its UTF-8 bytes, for the caller to clear.
     * @throws VaultException If it holds a lone surrogate, which UTF-8 cannot carry.
     */
    static byte[] utf8(final char[] passphrase) {
        final ByteBuffer encoded;
        try {
            encoded =
                    StandardCharsets.UTF_8
                            .newEncoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .encode(CharBuffer.wrap(passphrase));
        } catch (CharacterCodingException ex) {
            throw new VaultException("The passphrase holds a character UTF-8 cannot carry", ex);
        }
        try {
            return Arrays.copyOfRange(
                    encoded.array(),
                    encoded.arrayOffset() + encoded.position(),
                    encoded.arrayOffset() + encoded.limit());
        } finally {
            Arrays.fill(encoded.array(), (byte) 0);
        }
    }

    /**
     * Decodes UTF-8 into a passphrase without making a {@code String} of it.
     *
     * @param bytes The bytes the kernel kept.
     * @return The passphrase, for the caller to clear.
     */
    static char[] chars(final byte[] bytes) {
        final CharBuffer decoded;
        try {
            decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPLACE)
                            .onUnmappableCharacter(CodingErrorAction.REPLACE)
                            .decode(ByteBuffer.wrap(bytes));
        } catch (CharacterCodingException ex) {
            // REPLACE never reports; kept for the signature.
            throw new VaultException("The cached passphrase is not UTF-8", ex);
        }
        try {
            return Arrays.copyOfRange(
                    decoded.array(),
                    decoded.arrayOffset() + decoded.position(),
                    decoded.arrayOffset() + decoded.limit());
        } finally {
            Arrays.fill(decoded.array(), '\0');
        }
    }

    /**
     * What became of the cached passphrase.
     *
     * <p>Three outcomes rather than two, because "nothing was cached" and "I could not tell" are
     * different things to say to somebody who has just asked for a secret to be dropped.
     */
    public enum Forgotten {

        /** It was cached and is not any more. */
        CLEARED,

        /** There was nothing cached: absent, expired or revoked, and a retry changes none of it. */
        NOTHING_CACHED,

        /** The keyring could not answer, so whether anything is still cached is not known. */
        UNKNOWN
    }

    /**
     * Removes the cached passphrase.
     *
     * <p><strong>A failure is never reported as absence.</strong> The search returns {@code -1} for
     * any reason at all, and treating that as "nothing was cached" told an operator the passphrase
     * was gone while it was still in the keyring - a claim about a secret that had not been
     * checked. Only absence, expiry and revocation are answers; everything else is {@link
     * Forgotten#UNKNOWN}.
     *
     * @return What was established.
     */
    public Forgotten forget() {

        if (!available()) {
            return Forgotten.NOTHING_CACHED;
        }

        try (Arena arena = Arena.ofConfined()) {

            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final MethodHandle search =
                    handle(
                            "keyctl_search",
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT);
            final MethodHandle unlink =
                    handle(
                            "keyctl_unlink",
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT);

            long serial = -1L;
            int failure = 0;
            for (final int keyring : SEARCHED) {
                serial =
                        (long)
                                search.invokeExact(
                                        errno,
                                        keyring,
                                        arena.allocateFrom(TYPE),
                                        arena.allocateFrom(description),
                                        0);
                if (serial != -1L) {
                    break;
                }
                // The worst answer wins: one keyring saying "not here" does not settle it when
                // another said it could not tell.
                final int said = errorNumber(errno);
                failure = missing(said) && !missing(failure) && failure != 0 ? failure : said;
            }
            if (serial == -1L) {
                return missing(failure) ? Forgotten.NOTHING_CACHED : Forgotten.UNKNOWN;
            }
            if ((long) unlink.invokeExact(errno, (int) serial, KEY_SPEC_USER_KEYRING) == -1L) {
                // It was found and could not be removed, which is the one case that must never read
                // as cleared.
                return Forgotten.UNKNOWN;
            }
            return Forgotten.CLEARED;

        } catch (Throwable ex) {
            return Forgotten.UNKNOWN;
        }
    }

    /**
     * Tells whether an errno means the key is not there to be had.
     *
     * @param errno What the kernel said.
     * @return Whether that settles it as absence.
     */
    static boolean missing(int errno) {
        return errno == ENOKEY || errno == EKEYEXPIRED || errno == EKEYREVOKED;
    }

    private static void requireAvailable() {
        if (!available()) {
            throw new VaultException(
                    "libkeyutils is not available, so the kernel keyring"
                            + " cannot be used on this host");
        }
    }

    /**
     * Says why the keyring cannot be used, from what asking it answered.
     *
     * @param loaded Whether libkeyutils loaded.
     * @param result What {@code request_key} for a key nobody made returned: a key, or -1.
     * @param errno The errno it left when it returned -1; ENOKEY means the kernel answered.
     * @return The reason as a sentence, or empty when the keyring can be used.
     */
    static String reason(final boolean loaded, final int result, final int errno) {
        if (!loaded) {
            return "libkeyutils is not installed";
        }
        if (result != -1 || errno == ENOKEY) {
            return "";
        }
        // ENOSYS is what a container's default seccomp profile answers for add_key and keyctl; it
        // is named, since "the keyring is unavailable" alone reads as a missing package.
        return errno == ENOSYS
                ? "the kernel refuses the keyring here (errno "
                        + errno
                        + "), as a container's seccomp profile does"
                : "the kernel refuses the keyring here (errno " + errno + ")";
    }

    /** Why the keyring cannot be used by this process, asked once: empty when it can. */
    private static final String UNAVAILABLE = probe();

    /**
     * Asks the kernel for a key nobody made, which changes nothing: it answers ENOKEY where the
     * keyring works. Measured on 2026-10-19 under podman's default seccomp profile: {@code keyctl}
     * still answered there, reading the keyring's id and searching it, while {@code request_key}
     * and {@code add_key} answered ENOSYS. So the probe is a call that storing needs, not one that
     * merely reads.
     */
    private static String probe() {
        if (KEYUTILS == null) {
            return reason(false, -1, 0);
        }
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final int key =
                    (int)
                            handle(
                                            "request_key",
                                            ValueLayout.JAVA_INT,
                                            ValueLayout.ADDRESS,
                                            ValueLayout.ADDRESS,
                                            ValueLayout.ADDRESS,
                                            ValueLayout.JAVA_INT)
                                    .invokeExact(
                                            errno,
                                            arena.allocateFrom(TYPE),
                                            arena.allocateFrom("porelo:probe:nobody-made-this"),
                                            MemorySegment.NULL,
                                            0);
            return reason(true, key, errorNumber(errno));
        } catch (Throwable ex) {
            return "the kernel keyring could not be asked: " + ex.getMessage();
        }
    }

    private static int errorNumber(MemorySegment errno) {
        return (int) ERRNO_HANDLE.get(errno, 0L);
    }

    /**
     * A passphrase source backed by the kernel keyring.
     *
     * @param description Key description.
     * @return Source that reads the cached passphrase.
     */
    public static PassphraseSource source(String description) {
        final KernelKeyring keyring = new KernelKeyring(description);
        return new PassphraseSource() {

            @Override
            public Optional<char[]> passphrase() {
                return keyring.read();
            }

            @Override
            public String name() {
                return "kernel-keyring";
            }
        };
    }
}
