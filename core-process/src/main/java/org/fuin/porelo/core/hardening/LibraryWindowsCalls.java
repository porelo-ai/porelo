package org.fuin.porelo.core.hardening;

import java.io.IOException;
import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.wire.WindowsCalls;
import org.jspecify.annotations.Nullable;

/** Windows' own calls for accounts, access lists and the bound of a started program (a job). */
public final class LibraryWindowsCalls implements WindowsCalls {

    private static final ValueLayout.OfInt WORD = ValueLayout.JAVA_INT;

    private static final AddressLayout POINTER = ValueLayout.ADDRESS;

    /** The most bytes of an identifier's memory and of its text. */
    private static final int MOST = 512;

    private static final int MOST_OF_A_PATH = 32_767;

    /** Stands for the running process where a handle is asked for. */
    private static final long THIS_PROCESS = -1;

    private static final int TOKEN_QUERY = 0x8;

    private static final int TOKEN_USER = 1;

    /** A file or folder, asked for its owner and its access list. */
    private static final int FILE = 1;

    private static final int OWNER_AND_LIST = 0x1 | 0x4;

    /** The owner and an access list that takes nothing over from above. */
    private static final int OWNER_AND_LIST_ALONE = OWNER_AND_LIST | 0x80000000;

    private static final int ALREADY_EXISTS = 183;

    /** The size of {@code SECURITY_ATTRIBUTES} and where the descriptor stands in it. */
    private static final int ATTRIBUTES_SIZE = 24;

    private static final int DESCRIPTOR_AT = 8;

    /** Where an access list holds its size and its count, and where its entries begin. */
    private static final int LIST_SIZE_AT = 2;

    private static final int LIST_COUNT_AT = 4;

    private static final int LIST_HEAD = 8;

    /** Where an entry holds its flags, its size, its rights and its account. */
    private static final int ENTRY_FLAGS_AT = 1;

    private static final int ENTRY_SIZE_AT = 2;

    private static final int ENTRY_RIGHTS_AT = 4;

    private static final int ENTRY_ACCOUNT_AT = 8;

    /** The rights a process is opened with to put it into a job: to end it, to set its quota. */
    private static final int TERMINATE_AND_SET_QUOTA = 0x0001 | 0x0100;

    /** The size of {@code JOBOBJECT_EXTENDED_LIMIT_INFORMATION} and where its members stand. */
    private static final int LIMITS_SIZE = 144;

    private static final int EXTENDED_LIMITS = 9;

    private static final int LIMIT_FLAGS_AT = 16;

    private static final int PROCESS_MEMORY_AT = 112;

    /** A bound for each process, and all of them ended with the job's last handle. */
    private static final int PROCESS_MEMORY_AND_END_WITH_JOB = 0x0100 | 0x2000;

    /** For {@link java.util.ServiceLoader}. */
    public LibraryWindowsCalls() {}

    /** Loaded at the first call, which only Windows makes. */
    private static final class Functions {

        private static final Linker.Option SAVED = Linker.Option.captureCallState("GetLastError");

        static final long ERROR_AT =
                Linker.Option.captureStateLayout()
                        .byteOffset(MemoryLayout.PathElement.groupElement("GetLastError"));

        private static final SymbolLookup ACCOUNTS =
                SymbolLookup.libraryLookup("advapi32.dll", Arena.global());

        private static final SymbolLookup KERNEL =
                SymbolLookup.libraryLookup("kernel32.dll", Arena.global());

        static final MethodHandle OPEN_PROCESS_TOKEN =
                yes(ACCOUNTS, "OpenProcessToken", POINTER, WORD, POINTER);

        static final MethodHandle GET_TOKEN_INFORMATION =
                yes(ACCOUNTS, "GetTokenInformation", POINTER, WORD, POINTER, WORD, POINTER);

        static final MethodHandle SID_TO_TEXT =
                yes(ACCOUNTS, "ConvertSidToStringSidW", POINTER, POINTER);

        static final MethodHandle TEXT_TO_DESCRIPTOR =
                yes(
                        ACCOUNTS,
                        "ConvertStringSecurityDescriptorToSecurityDescriptorW",
                        POINTER,
                        WORD,
                        POINTER,
                        POINTER);

        static final MethodHandle READ_SECURITY =
                yes(
                        ACCOUNTS,
                        "GetNamedSecurityInfoW",
                        POINTER,
                        WORD,
                        WORD,
                        POINTER,
                        POINTER,
                        POINTER,
                        POINTER,
                        POINTER);

        static final MethodHandle SET_SECURITY =
                yes(ACCOUNTS, "SetFileSecurityW", POINTER, WORD, POINTER);

        static final MethodHandle CREATE_DIRECTORY =
                yes(KERNEL, "CreateDirectoryW", POINTER, POINTER);

        static final MethodHandle CLOSE_HANDLE = yes(KERNEL, "CloseHandle", POINTER);

        static final MethodHandle LOCAL_FREE =
                of(KERNEL, "LocalFree", FunctionDescriptor.of(POINTER, POINTER));

        static final MethodHandle CREATE_JOB =
                of(KERNEL, "CreateJobObjectW", FunctionDescriptor.of(POINTER, POINTER, POINTER));

        static final MethodHandle SET_JOB =
                yes(KERNEL, "SetInformationJobObject", POINTER, WORD, POINTER, WORD);

        static final MethodHandle OPEN_PROCESS =
                of(KERNEL, "OpenProcess", FunctionDescriptor.of(POINTER, WORD, WORD, WORD));

        static final MethodHandle ASSIGN =
                yes(KERNEL, "AssignProcessToJobObject", POINTER, POINTER);

        /** A function that answers a number. */
        private static MethodHandle yes(
                final SymbolLookup library, final String name, final MemoryLayout... takes) {
            return of(library, name, FunctionDescriptor.of(WORD, takes));
        }

        private static MethodHandle of(
                final SymbolLookup library, final String name, final FunctionDescriptor shape) {
            return Linker.nativeLinker()
                    .downcallHandle(
                            library.find(name)
                                    .orElseThrow(
                                            () -> new HardeningException("Windows has no " + name)),
                            shape,
                            SAVED);
        }
    }

    /** One question to Windows, its memory freed behind it. */
    @FunctionalInterface
    private interface Question<T> {
        T ask(Arena arena, MemorySegment error) throws Throwable;
    }

    private static <T> T asked(final Question<T> question) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            return question.ask(arena, arena.allocate(Linker.Option.captureStateLayout()));
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked: " + ex, ex);
        }
    }

    private static void require(
            final boolean done, final String function, final MemorySegment error)
            throws IOException {
        if (!done) {
            throw refused(function, error.get(WORD, Functions.ERROR_AT));
        }
    }

    /** {@code ERROR_PIPE_BUSY}. */
    private static final int PIPE_BUSY = 231;

    /** {@code ERROR_INVALID_PARAMETER}. */
    private static final int INVALID_PARAMETER = 87;

    /** Where Windows keeps its named pipes. */
    private static final String PIPES = "\\\\.\\pipe\\";

    private static IOException refused(final String function, final int code) {
        final String said = "Windows refused " + function + " (error " + code + ")";
        return code == PIPE_BUSY ? new Busy(said) : new IOException(said);
    }

    @Override
    public String account() throws IOException {
        return asked(
                (arena, error) -> {
                    final MemorySegment token = arena.allocate(POINTER);
                    final int opened =
                            (int)
                                    Functions.OPEN_PROCESS_TOKEN.invokeExact(
                                            error,
                                            MemorySegment.ofAddress(THIS_PROCESS),
                                            TOKEN_QUERY,
                                            token);
                    require(opened != 0, "OpenProcessToken", error);
                    final MemorySegment held = token.get(POINTER, 0);
                    try {
                        final MemorySegment user = arena.allocate(MOST, POINTER.byteAlignment());
                        final int read =
                                (int)
                                        Functions.GET_TOKEN_INFORMATION.invokeExact(
                                                error,
                                                held,
                                                TOKEN_USER,
                                                user,
                                                MOST,
                                                arena.allocate(WORD));
                        require(read != 0, "GetTokenInformation", error);
                        // The answer begins with the address of the identifier.
                        return text(arena, error, user.get(POINTER, 0));
                    } finally {
                        closed(error, held);
                    }
                });
    }

    @Override
    public Security security(final Path file) throws IOException {
        return asked(
                (arena, error) -> {
                    final MemorySegment owner = arena.allocate(POINTER);
                    final MemorySegment list = arena.allocate(POINTER);
                    final MemorySegment descriptor = arena.allocate(POINTER);
                    final int code =
                            (int)
                                    Functions.READ_SECURITY.invokeExact(
                                            error,
                                            wide(arena, file.toString()),
                                            FILE,
                                            OWNER_AND_LIST,
                                            owner,
                                            MemorySegment.NULL,
                                            list,
                                            MemorySegment.NULL,
                                            descriptor);
                    if (code != 0) {
                        final IOException refused =
                                refused("GetNamedSecurityInfoW for " + file, code);
                        // So Windows answers here for a pipe whose places are all taken.
                        throw code == INVALID_PARAMETER && file.toString().startsWith(PIPES)
                                ? new Busy(String.valueOf(refused.getMessage()))
                                : refused;
                    }
                    try {
                        final MemorySegment named = owner.get(POINTER, 0);
                        if (named.address() == 0) {
                            throw new IOException("Windows names no owner of " + file);
                        }
                        final MemorySegment entries = list.get(POINTER, 0);
                        return new Security(
                                text(arena, error, named),
                                entries.address() == 0
                                        ? null
                                        : entries(whole(entries), sid -> text(arena, error, sid)));
                    } finally {
                        freed(error, descriptor.get(POINTER, 0));
                    }
                });
    }

    /** Writes an identifier as text. */
    @FunctionalInterface
    interface Text {
        String of(MemorySegment identifier) throws Throwable;
    }

    /** An access list, as long as it says it is. */
    private static MemorySegment whole(final MemorySegment list) {
        final int size = small(list.reinterpret(LIST_HEAD), LIST_SIZE_AT);
        return list.reinterpret(size);
    }

    /** Reads the entries of an access list in the shape Windows keeps it. */
    static List<Entry> entries(final MemorySegment list, final Text text) throws Throwable {
        final List<Entry> entries = new ArrayList<>();
        long at = LIST_HEAD;
        for (int left = small(list, LIST_COUNT_AT); left > 0; left--) {
            final int type = Byte.toUnsignedInt(list.get(ValueLayout.JAVA_BYTE, at));
            final int flags =
                    Byte.toUnsignedInt(list.get(ValueLayout.JAVA_BYTE, at + ENTRY_FLAGS_AT));
            final int size = small(list, at + ENTRY_SIZE_AT);
            if (size < ENTRY_ACCOUNT_AT) {
                throw new IOException("An access list has an entry of " + size + " bytes");
            }
            final MemorySegment entry = list.asSlice(at, size);
            final int rights = entry.get(ValueLayout.JAVA_INT_UNALIGNED, ENTRY_RIGHTS_AT);
            entries.add(
                    new Entry(
                            type,
                            flags,
                            rights,
                            type <= 1 ? text.of(entry.asSlice(ENTRY_ACCOUNT_AT)) : ""));
            at += size;
        }
        return entries;
    }

    private static int small(final MemorySegment from, final long at) {
        return Short.toUnsignedInt(from.get(ValueLayout.JAVA_SHORT_UNALIGNED, at));
    }

    /**
     * Looked up apart from the others: where Windows has no such function, no program is packaged.
     */
    private static final class Package {

        static final @Nullable MethodHandle PATH =
                SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
                        .find("GetCurrentPackagePath")
                        .map(
                                address ->
                                        Linker.nativeLinker()
                                                .downcallHandle(
                                                        address,
                                                        FunctionDescriptor.of(
                                                                WORD, POINTER, POINTER),
                                                        Functions.SAVED))
                        .orElse(null);
    }

    @Override
    public Optional<Path> runningPackage() throws IOException {
        final MethodHandle call = Package.PATH;
        if (call == null) {
            return Optional.empty();
        }
        return asked(
                (arena, error) -> {
                    final MemorySegment length = arena.allocate(WORD);
                    // The most characters a path of Windows has.
                    length.set(WORD, 0, MOST_OF_A_PATH);
                    final MemorySegment path =
                            arena.allocate(2L * MOST_OF_A_PATH, POINTER.byteAlignment());
                    final int code = (int) call.invokeExact(error, length, path);
                    return code == 0
                            ? Optional.of(Path.of(path.getString(0, StandardCharsets.UTF_16LE)))
                            : Optional.empty();
                });
    }

    @Override
    public void createClosed(final Path folder) throws IOException {
        closedBy(
                "OICI",
                (arena, error, descriptor) -> {
                    final MemorySegment attributes =
                            arena.allocate(ATTRIBUTES_SIZE, POINTER.byteAlignment());
                    attributes.set(WORD, 0, ATTRIBUTES_SIZE);
                    attributes.set(POINTER, DESCRIPTOR_AT, descriptor);
                    final int created =
                            (int)
                                    Functions.CREATE_DIRECTORY.invokeExact(
                                            error, wide(arena, folder.toString()), attributes);
                    if (created == 0 && error.get(WORD, Functions.ERROR_AT) == ALREADY_EXISTS) {
                        throw new FileAlreadyExistsException(folder.toString());
                    }
                    require(created != 0, "CreateDirectoryW for " + folder, error);
                });
    }

    @Override
    public void close(final Path path) throws IOException {
        closedBy(
                Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? "OICI" : "",
                (arena, error, descriptor) -> {
                    final int set =
                            (int)
                                    Functions.SET_SECURITY.invokeExact(
                                            error,
                                            wide(arena, path.toString()),
                                            OWNER_AND_LIST_ALONE,
                                            descriptor);
                    require(set != 0, "SetFileSecurityW for " + path, error);
                });
    }

    /** Uses what says that something belongs to this account and is open to it alone. */
    @FunctionalInterface
    private interface Closing {
        void with(Arena arena, MemorySegment error, MemorySegment descriptor) throws Throwable;
    }

    private void closedBy(final String flags, final Closing closing) throws IOException {
        final String own = account();
        asked(
                (arena, error) -> {
                    final MemorySegment made = arena.allocate(POINTER);
                    final int read =
                            (int)
                                    Functions.TEXT_TO_DESCRIPTOR.invokeExact(
                                            error,
                                            wide(
                                                    arena,
                                                    "O:%1$sD:P(A;%2$s;FA;;;%1$s)"
                                                            .formatted(own, flags)),
                                            1,
                                            made,
                                            MemorySegment.NULL);
                    require(
                            read != 0,
                            "ConvertStringSecurityDescriptorToSecurityDescriptorW",
                            error);
                    final MemorySegment descriptor = made.get(POINTER, 0);
                    try {
                        closing.with(arena, error, descriptor);
                    } finally {
                        freed(error, descriptor);
                    }
                    return true;
                });
    }

    @Override
    public void hold(final Process process, final long bytes) throws IOException {
        final MemorySegment job =
                asked(
                        (arena, error) -> {
                            final MemorySegment made =
                                    (MemorySegment)
                                            Functions.CREATE_JOB.invokeExact(
                                                    error, MemorySegment.NULL, MemorySegment.NULL);
                            require(made.address() != 0, "CreateJobObjectW", error);
                            return made;
                        });
        try {
            asked(
                    (arena, error) -> {
                        bound(arena, error, job, bytes);
                        assign(error, job, process);
                        return true;
                    });
        } catch (IOException | RuntimeException ex) {
            released(job);
            if (process.isAlive()) {
                throw ex;
            }
            // The process itself ended before it could be held.
            return;
        }
        process.onExit().whenComplete((ended, failed) -> released(job));
    }

    private static void bound(
            final Arena arena, final MemorySegment error, final MemorySegment job, final long bytes)
            throws Throwable {
        final MemorySegment limits = arena.allocate(LIMITS_SIZE, POINTER.byteAlignment());
        limits.set(WORD, LIMIT_FLAGS_AT, PROCESS_MEMORY_AND_END_WITH_JOB);
        limits.set(ValueLayout.JAVA_LONG, PROCESS_MEMORY_AT, bytes);
        final int set =
                (int)
                        Functions.SET_JOB.invokeExact(
                                error, job, EXTENDED_LIMITS, limits, LIMITS_SIZE);
        require(set != 0, "SetInformationJobObject", error);
    }

    private static void assign(
            final MemorySegment error, final MemorySegment job, final Process process)
            throws Throwable {
        final MemorySegment opened =
                (MemorySegment)
                        Functions.OPEN_PROCESS.invokeExact(
                                error, TERMINATE_AND_SET_QUOTA, 0, (int) process.pid());
        require(opened.address() != 0, "OpenProcess", error);
        try {
            final int assigned = (int) Functions.ASSIGN.invokeExact(error, job, opened);
            require(assigned != 0, "AssignProcessToJobObject", error);
        } finally {
            closed(error, opened);
        }
    }

    /** Closes the only handle of a job, which ends what is still in it. */
    private static void released(final MemorySegment job) {
        try (Arena arena = Arena.ofConfined()) {
            closed(arena.allocate(Linker.Option.captureStateLayout()), job);
        } catch (Throwable ex) {
            throw new HardeningException("A job of Windows could not be closed", ex);
        }
    }

    private static void closed(final MemorySegment error, final MemorySegment handle)
            throws Throwable {
        final int done = (int) Functions.CLOSE_HANDLE.invokeExact(error, handle);
        require(done != 0, "CloseHandle", error);
    }

    private static void freed(final MemorySegment error, final MemorySegment memory)
            throws Throwable {
        final MemorySegment left = (MemorySegment) Functions.LOCAL_FREE.invokeExact(error, memory);
        require(left.address() == 0, "LocalFree", error);
    }

    private static MemorySegment wide(final Arena arena, final String text) {
        return arena.allocateFrom(text, StandardCharsets.UTF_16LE);
    }

    private static String text(
            final Arena arena, final MemorySegment error, final MemorySegment identifier)
            throws Throwable {
        final MemorySegment made = arena.allocate(POINTER);
        final int done = (int) Functions.SID_TO_TEXT.invokeExact(error, identifier, made);
        require(done != 0, "ConvertSidToStringSidW", error);
        final MemorySegment written = made.get(POINTER, 0);
        try {
            return written.reinterpret(MOST).getString(0, StandardCharsets.UTF_16LE);
        } finally {
            freed(error, written);
        }
    }
}
