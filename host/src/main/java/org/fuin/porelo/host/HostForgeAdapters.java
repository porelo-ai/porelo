package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/** Root's installed adapters: no account directory or environment-derived executable is run. */
final class HostForgeAdapters {
    private static final Duration DESCRIBE = Duration.ofSeconds(10);
    private static final int MAX_DEPTH = 32;
    private static final int MAX_ENTRIES = 4096;

    record FileOwner(int uid, int mode) {}

    @FunctionalInterface
    interface Ownership {
        FileOwner read(Path path) throws IOException;
    }

    private final Path directory;
    private final Path sockets;
    private final Ownership ownership;
    private final LimitFactors limits;

    HostForgeAdapters(ProjectFiles files, LimitFactors limits) {
        this(
                files.at(AdapterDirectory.PACKAGED.toString()),
                files.at("/run/porelo-host/forge-adapters"),
                path ->
                        new FileOwner(
                                (int)
                                        Files.getAttribute(
                                                path, "unix:uid", LinkOption.NOFOLLOW_LINKS),
                                (int) Files.getAttribute(path, "unix:mode")),
                limits);
    }

    HostForgeAdapters(Path directory, Path sockets, Ownership ownership, LimitFactors limits) {
        this.directory = directory;
        this.sockets = sockets;
        this.ownership = ownership;
        this.limits = limits;
    }

    CentralForge open(String origin, char[] token) {
        final ForgeAccess access = new ForgeAccess(origin, new String(token));
        return new CentralForge(() -> connect(access), limits);
    }

    void trusted(Path path) throws IOException {
        // Both the path used and every link target must be beyond an unprivileged writer's reach.
        for (@org.jspecify.annotations.Nullable Path next = path.toAbsolutePath().normalize();
                next != null;
                next = next.getParent()) {
            check(next);
        }
        final Path real = path.toRealPath();
        for (@org.jspecify.annotations.Nullable Path next = real;
                next != null;
                next = next.getParent()) {
            check(next);
        }
    }

    private void check(Path path) throws IOException {
        final FileOwner owner = ownership.read(path);
        if ((owner.mode() & 0022) != 0) {
            throw new HostRefusal(69, path + " is writable by group or others");
        }
        if (owner.uid() != 0) {
            throw new HostRefusal(69, path + " is not owned by root");
        }
    }

    private void trustedTree() throws IOException {
        Files.walkFileTree(
                directory,
                EnumSet.of(FileVisitOption.FOLLOW_LINKS),
                MAX_DEPTH + 1,
                new SimpleFileVisitor<>() {
                    private int entries;

                    private FileVisitResult entry(Path path) throws IOException {
                        if (++entries > MAX_ENTRIES) {
                            throw new HostRefusal(
                                    69, directory + ": the forge adapter tree is too large");
                        }
                        if (directory.relativize(path).getNameCount() > MAX_DEPTH) {
                            throw new HostRefusal(
                                    69, directory + ": the forge adapter tree is too deep");
                        }
                        trusted(path);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path path, BasicFileAttributes attributes) throws IOException {
                        return entry(path);
                    }

                    @Override
                    public FileVisitResult visitFile(Path path, BasicFileAttributes attributes)
                            throws IOException {
                        return entry(path);
                    }
                });
    }

    void socketDirectory() throws IOException {
        final Path parent = ProjectFiles.parent(sockets);
        if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
            trusted(ProjectFiles.parent(parent));
            Files.createDirectory(
                    parent,
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x")));
            Files.setAttribute(parent, "unix:mode", 0755);
        }
        trusted(parent);
        if (!Files.exists(sockets, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(
                    sockets,
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
            Files.setAttribute(sockets, "unix:mode", 0700);
        }
        trusted(sockets);
        if ((ownership.read(sockets).mode() & 0077) != 0) {
            throw new HostRefusal(69, sockets + " is not owner-only");
        }
    }

    private static String repository(ProjectAddress address) {
        return address.origin() + "/" + address.owner() + "/" + address.repository();
    }

    private CentralForge.Admin connect(ForgeAccess access) {
        try {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                throw new HostRefusal(
                        69,
                        "no installed forge adapter covers "
                                + java.net.URI.create(access.api()).getHost());
            }
            trustedTree();
            final List<AdapterDirectory.Found> found =
                    new AdapterDirectory(List.of(directory)).all(limits.services(DESCRIBE));
            final List<AdapterDescription> descriptions = new ArrayList<>();
            for (var adapter : found) {
                if (adapter.refusal() != null) throw new HostRefusal(69, adapter.refusal());
                final AdapterDescription description = adapter.description();
                if (description != null && description.service("admin").isPresent())
                    descriptions.add(description);
            }
            final AddressInstance.Found chosen =
                    AddressInstance.of(
                            descriptions.stream()
                                    .map(
                                            each ->
                                                    new AddressInstance.Hosting(
                                                            each.adapter(), each.gitAddresses()))
                                    .toList(),
                            access.api() + "/o/r");
            if (!chosen.found()) {
                throw new HostRefusal(
                        69,
                        chosen.ambiguous()
                                ? "several installed forge adapters cover "
                                        + java.net.URI.create(access.api()).getHost()
                                : "no installed forge adapter covers "
                                        + java.net.URI.create(access.api()).getHost());
            }
            final var adapter =
                    found.stream()
                            .filter(each -> each.name().equals(chosen.adapter()))
                            .findFirst()
                            .orElseThrow();
            trusted(adapter.executable());
            socketDirectory();
            final InstalledAdminWriter writer =
                    new InstalledAdminWriter(
                            adapter.name(),
                            new AdapterDirectory(List.of(directory)),
                            sockets.resolve("forge-" + UUID.randomUUID() + ".sock"),
                            limits);
            return new CentralForge.Admin() {
                @Override
                public List<DeployKey> list(ProjectAddress address) {
                    return writer.deployKeys(access, repository(address));
                }

                @Override
                public DeployKeyAdded add(
                        ProjectAddress address, String title, String key, boolean readOnly) {
                    return writer.addDeployKey(access, repository(address), title, key, readOnly);
                }

                @Override
                public void remove(ProjectAddress address, String id) {
                    writer.removeDeployKey(access, repository(address), id);
                }

                @Override
                public void close() {
                    writer.close();
                }
            };
        } catch (IOException | java.io.UncheckedIOException ex) {
            throw new HostRefusal(
                    69, directory + ": the root-owned forge adapter could not be read");
        }
    }
}
