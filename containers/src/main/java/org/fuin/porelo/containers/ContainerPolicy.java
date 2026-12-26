package org.fuin.porelo.containers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * What the approved project lets a task's build start, as the task's start wrote it on this host.
 * The server reads this alone, so nothing the workspace holds changes it.
 *
 * @param images The images, each with the content it was resolved to.
 * @param processors How many processors the task has, which the build is told.
 * @param cgroupParent The slice the task shares with its containers, or {@code null} for none,
 *     which a task under gVisor cannot have: nothing else would bound its containers.
 * @param gvisor Whether the task runs under gVisor, and with it each of its containers.
 * @param taskImage The id of the image of the task's own container, 64 digits.
 * @param carrier The program that carries connections into a container.
 */
public record ContainerPolicy(
        List<Image> images,
        int processors,
        @Nullable String cgroupParent,
        boolean gvisor,
        String taskImage,
        Carrier carrier) {

    private static final long VERSION = 1;

    private static final String GVISOR = "gvisor";

    private static final String STANDARD = "standard";

    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    private static final Pattern SLICE =
            Pattern.compile("[A-Za-z0-9/_.@:\\\\][A-Za-z0-9/_.@:\\\\-]*");

    /**
     * One image.
     *
     * @param reference The name as the project file has it.
     * @param name That name in its one full form.
     * @param id The id of its content on this host, 64 digits.
     * @param digest The digest it was resolved to at the task's start.
     */
    public record Image(String reference, ImageName name, String id, String digest) {

        /** Constructor with validation. */
        public Image {
            if (!name.equals(ImageName.parse(reference))) {
                throw new IllegalArgumentException(
                        "the name of " + reference + " is not what it normalizes to");
            }
            if (!ID.matcher(id).matches() || !DIGEST.matcher(digest).matches()) {
                throw new IllegalArgumentException(
                        "the id or the digest of " + reference + " is none");
            }
        }

        /**
         * Creates one from what the start resolved.
         *
         * @param reference The name as the project file has it.
         * @param id The image's id, with or without {@code sha256:} before it.
         * @param digest Its digest.
         * @return The image.
         * @throws IllegalArgumentException When one of them is none.
         */
        public static Image of(final String reference, final String id, final String digest) {
            return new Image(
                    reference,
                    ImageName.parse(reference),
                    id.startsWith("sha256:") ? id.substring("sha256:".length()) : id,
                    digest);
        }

        private boolean isMeantBy(final ImageName asked) {
            if (!name.sameRepository(asked)) {
                return false;
            }
            final String wanted = asked.digest();
            if (wanted == null) {
                return asked.tag() != null && asked.tag().equals(name.tag());
            }
            return (wanted.equals(digest) || wanted.equals(name.digest()))
                    && (asked.tag() == null || asked.tag().equals(name.tag()));
        }
    }

    /**
     * The program that carries connections into a container, with its loader and its libraries, as
     * the task's start copied them out of the task's image.
     *
     * @param folder The folder on this host that holds them, which each container has read-only.
     * @param loader The file name of the loader in it.
     */
    public record Carrier(Path folder, String loader) {

        /** The file name of the program in the folder. */
        public static final String PROGRAM = "socat";

        private static final Pattern FOLDER = Pattern.compile("/[^:,\\p{Cntrl}]+");

        private static final Pattern LOADER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

        /** Constructor with validation: podman reads what follows a colon as another part. */
        public Carrier {
            if (!FOLDER.matcher(folder.toString()).matches()
                    || !folder.equals(folder.normalize())) {
                throw new IllegalArgumentException(
                        "the carrying program's folder is no plain path");
            }
            if (!LOADER.matcher(loader).matches()) {
                throw new IllegalArgumentException("the carrying program's loader is no file name");
            }
        }

        /** Refuses to go on without it: no connection would ever reach the container. */
        void require() {
            for (final String each : List.of(PROGRAM, loader)) {
                if (!Files.isRegularFile(folder.resolve(each), LinkOption.NOFOLLOW_LINKS)) {
                    throw new EngineException(
                            each
                                    + ", which carries connections into a container, is missing on"
                                    + " this host: start the task anew");
                }
            }
        }
    }

    /** Constructor with validation. */
    public ContainerPolicy {
        images = List.copyOf(images);
        if (processors < 1) {
            throw new IllegalArgumentException("a task has at least one processor");
        }
        if (cgroupParent != null && !SLICE.matcher(cgroupParent).matches()) {
            throw new IllegalArgumentException("the slice's name is none");
        }
        if (gvisor && cgroupParent == null) {
            throw new IllegalArgumentException("a task under gVisor has a slice");
        }
        if (!ID.matcher(taskImage).matches()) {
            throw new IllegalArgumentException("the id of the task's image is none");
        }
        for (int i = 0; i < images.size(); i++) {
            for (int j = 0; j < i; j++) {
                final ImageName one = images.get(i).name();
                final ImageName other = images.get(j).name();
                if (one.sameRepository(other)
                        && Objects.equals(one.tag(), other.tag())
                        && (one.tag() != null || Objects.equals(one.digest(), other.digest()))) {
                    throw new IllegalArgumentException(one.familiar() + " is named twice");
                }
            }
        }
    }

    /**
     * Finds the image a build asks for.
     *
     * @param asked The name as the build has it.
     * @return The image the project names.
     * @throws Refused When the project names none such.
     */
    Image named(final String asked) {
        final ImageName name;
        try {
            name = ImageName.parse(asked);
        } catch (IllegalArgumentException ex) {
            throw new Refused(403, StrictObject.shown(String.valueOf(ex.getMessage())));
        }
        return images.stream()
                .filter(each -> each.isMeantBy(name))
                .findFirst()
                .orElseThrow(
                        () ->
                                new Refused(
                                        403,
                                        "the image '"
                                                + StrictObject.shown(asked)
                                                + "' is not one of this project's: name it in the"
                                                + " project file under containers.images and start"
                                                + " the task anew"));
    }

    /**
     * Writes the file, for this account alone.
     *
     * @param file Where.
     * @throws IOException When it cannot be written.
     */
    public void write(final Path file) throws IOException {
        final List<Object> written = new ArrayList<>();
        for (final Image each : images) {
            final Map<String, Object> image = new LinkedHashMap<>();
            image.put("reference", each.reference());
            image.put("name", each.name().normalized());
            image.put("id", each.id());
            image.put("digest", each.digest());
            written.add(image);
        }
        final Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", VERSION);
        root.put("images", written);
        root.put("processors", processors);
        if (cgroupParent != null) {
            root.put("cgroupParent", cgroupParent);
        }
        root.put("runtime", gvisor ? GVISOR : STANDARD);
        root.put("taskImage", taskImage);
        root.put("carrier", carrier.folder().toString());
        root.put("loader", carrier.loader());
        OwnFiles.replace(file, Json.write(root).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Reads the file.
     *
     * @param file Where.
     * @return The policy.
     * @throws IOException When it is missing, open to others, or not exactly what {@link #write}
     *     leaves; never taken as one that names nothing.
     */
    public static ContainerPolicy read(final Path file) throws IOException {
        try {
            final StrictObject root = StrictObject.parse(OwnFiles.read(file));
            if (root.number("version") != VERSION) {
                throw new IOException(file + " is of another version");
            }
            final List<Image> images = new ArrayList<>();
            for (final StrictObject each : root.objects("images")) {
                final Image image =
                        Image.of(
                                each.required("reference"),
                                each.required("id"),
                                each.required("digest"));
                if (!image.name().normalized().equals(each.required("name"))) {
                    throw new IOException(file + " names an image in two ways");
                }
                each.end(Map.of());
                images.add(image);
            }
            final String runtime = root.required("runtime");
            if (!runtime.equals(GVISOR) && !runtime.equals(STANDARD)) {
                throw new IOException(file + " names no runtime Porelo has");
            }
            final ContainerPolicy policy =
                    new ContainerPolicy(
                            images,
                            Math.toIntExact(root.number("processors")),
                            root.text("cgroupParent"),
                            runtime.equals(GVISOR),
                            root.required("taskImage"),
                            new Carrier(
                                    Path.of(root.required("carrier")), root.required("loader")));
            root.end(Map.of());
            return policy;
        } catch (Refused | IllegalArgumentException | ArithmeticException ex) {
            throw new IOException(file + " cannot be read: " + ex.getMessage(), ex);
        }
    }
}
