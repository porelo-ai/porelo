package org.fuin.porelo.containers;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * The objects a build is answered with, in Docker's own form and of a fixed set of members. Of this
 * machine they hold its architecture and the task's processors, and nothing else.
 */
final class Answers {

    private static final String ENGINE = "27.0.0-porelo";

    private static final boolean ARM = "aarch64".equals(System.getProperty("os.arch"));

    private Answers() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** An object of members in turn, name before value. */
    private static Map<String, @Nullable Object> object(final @Nullable Object... members) {
        final Map<String, @Nullable Object> object = new LinkedHashMap<>();
        for (int i = 0; i < members.length; i += 2) {
            object.put(String.valueOf(members[i]), members[i + 1]);
        }
        return object;
    }

    static Object version() {
        return object(
                "Version",
                ENGINE,
                "ApiVersion",
                Call.VERSION,
                "MinAPIVersion",
                Call.OLDEST,
                "GitCommit",
                "porelo",
                "GoVersion",
                "",
                "Os",
                "linux",
                "Arch",
                ARM ? "arm64" : "amd64",
                "KernelVersion",
                "");
    }

    static Object info(final int containers, final ContainerPolicy policy) {
        return object(
                "ID",
                "porelo",
                "Name",
                "porelo",
                "ServerVersion",
                ENGINE,
                "OperatingSystem",
                "Porelo",
                "OSType",
                "linux",
                "Architecture",
                ARM ? "aarch64" : "x86_64",
                "NCPU",
                policy.processors(),
                "MemTotal",
                0,
                "Containers",
                containers,
                "Images",
                policy.images().size(),
                "Driver",
                "overlay",
                "Labels",
                List.of());
    }

    static Object image(final ContainerPolicy.Image image) {
        return object(
                "Id",
                "sha256:" + image.id(),
                "ParentId",
                "",
                "RepoTags",
                tags(image),
                "RepoDigests",
                digests(image),
                "Created",
                0,
                "Size",
                0,
                "SharedSize",
                -1,
                "Containers",
                -1,
                "Labels",
                Map.of());
    }

    private static List<String> tags(final ContainerPolicy.Image image) {
        return image.name().tag() == null ? List.of() : List.of(image.name().familiar());
    }

    private static List<String> digests(final ContainerPolicy.Image image) {
        return List.of(image.name().repository() + "@" + image.digest());
    }

    static Object image(final ContainerPolicy.Image image, final Engine.Image seen) {
        final Map<String, Object> ports = new LinkedHashMap<>();
        seen.ports().forEach(each -> ports.put(each, Map.of()));
        return object(
                "Id", "sha256:" + image.id(),
                "RepoTags", tags(image),
                "RepoDigests", digests(image),
                "Created", utc(seen.created()),
                "Size", seen.size(),
                "Architecture", seen.architecture(),
                "Os", seen.os(),
                "Config",
                        object(
                                "Entrypoint", seen.entrypoint(),
                                "Cmd", seen.command(),
                                "User", seen.user(),
                                "WorkingDir", seen.workingDir(),
                                "ExposedPorts", ports));
    }

    /** Podman gives a time in this machine's own zone. */
    private static String utc(final String time) {
        try {
            return OffsetDateTime.parse(time).toInstant().toString();
        } catch (DateTimeException ex) {
            return "0001-01-01T00:00:00Z";
        }
    }

    /** Podman's word for how a container is, as Docker says it. */
    static String status(final Engine.Seen seen) {
        if (seen.running()) {
            return "running";
        }
        return switch (seen.status()) {
            case "created", "configured", "initialized" -> "created";
            default -> "exited";
        };
    }

    static Object container(final Containers.Look look) {
        final ContainerRecord record = look.record();
        final Engine.Seen seen = look.seen();
        final Environment environment = look.environment();
        if (environment == null) {
            throw Containers.takenDown();
        }
        final List<String> all = new ArrayList<>(record.entrypoint());
        all.addAll(record.command());
        final Map<String, Object> exposed = new LinkedHashMap<>();
        final Map<String, @Nullable Object> ports = new LinkedHashMap<>();
        for (final int each : record.exposed()) {
            exposed.put(each + "/tcp", Map.of());
            ports.put(each + "/tcp", null);
        }
        for (final int each : new TreeMap<>(record.ports()).keySet()) {
            final Integer at = record.bound().get(each);
            exposed.put(each + "/tcp", Map.of());
            ports.put(
                    each + "/tcp",
                    at == null
                            ? null
                            : List.of(object("HostIp", "0.0.0.0", "HostPort", at.toString())));
        }
        // No Health: that a container has none is how Docker says that none is checked.
        return object(
                "Id", record.id(),
                "Name", "/" + record.name(),
                "Created", utc(seen.created()),
                "Path", all.getFirst(),
                "Args", all.subList(1, all.size()),
                "Image", "sha256:" + record.imageId(),
                "State",
                        object(
                                "Status", status(seen),
                                "Running", seen.running(),
                                "Paused", false,
                                "Restarting", false,
                                "OOMKilled", seen.outOfMemory(),
                                "Dead", false,
                                "Pid", 0,
                                "ExitCode", seen.exitCode(),
                                "Error", "",
                                "StartedAt", utc(seen.started()),
                                "FinishedAt", utc(seen.finished())),
                "RestartCount", 0,
                "Driver", "overlay",
                "Mounts", List.of(),
                "HostConfig",
                        object(
                                "NetworkMode",
                                record.network() == null ? "bridge" : record.network().name()),
                "Config",
                        object(
                                "Image", record.image(),
                                "Hostname", record.id().substring(0, 12),
                                "Entrypoint", record.entrypoint(),
                                "Cmd", record.command(),
                                "Env", environment.entries(),
                                "User", record.user(),
                                "WorkingDir", record.workingDir(),
                                "Labels", record.labels(),
                                "ExposedPorts", exposed,
                                "Tty", false),
                "NetworkSettings",
                        object(
                                "IPAddress",
                                record.network() == null ? "127.0.0.1" : "",
                                "Gateway",
                                "",
                                "Ports",
                                ports,
                                "Networks",
                                networks(record)));
    }

    private static Object networks(final ContainerRecord record) {
        final NetworkRecord.Joined joined = record.network();
        return joined == null
                ? object(
                        "bridge",
                        object("NetworkID", "task", "IPAddress", "127.0.0.1", "Gateway", ""))
                : object(
                        joined.name(),
                        object(
                                "NetworkID", joined.id(),
                                "Aliases", joined.aliases(),
                                "IPAddress", address(record, joined),
                                "Gateway", ""));
    }

    /** One that waits for its start has an address already, but does not run for the build. */
    private static String address(final ContainerRecord record, final NetworkRecord.Joined joined) {
        return record.state() == ContainerState.PREPARED ? "" : joined.address();
    }

    /**
     * A network, with those of its containers that run.
     *
     * @param record The network.
     * @param in The containers in it, empty for a list, where Docker names none.
     */
    static Object network(final NetworkRecord record, final List<ContainerRecord> in) {
        final Map<String, Object> containers = new LinkedHashMap<>();
        for (final ContainerRecord each : in) {
            final NetworkRecord.Joined joined = each.network();
            if (joined != null && !address(each, joined).isEmpty()) {
                containers.put(
                        each.id(), object("Name", each.name(), "IPv4Address", joined.address()));
            }
        }
        return object(
                "Name",
                record.name(),
                "Id",
                record.id(),
                "Created",
                Instant.ofEpochSecond(record.created()).toString(),
                "Scope",
                "local",
                "Driver",
                "bridge",
                "EnableIPv6",
                false,
                "Internal",
                true,
                "Attachable",
                false,
                "Ingress",
                false,
                "IPAM",
                object("Driver", "default", "Options", Map.of(), "Config", List.of()),
                "Containers",
                containers,
                "Options",
                Map.of(),
                "Labels",
                record.labels());
    }

    static Object summary(final Containers.Look look) {
        final ContainerRecord record = look.record();
        final List<Object> ports = new ArrayList<>();
        new TreeMap<>(record.bound())
                .forEach(
                        (port, at) ->
                                ports.add(
                                        object(
                                                "IP",
                                                "0.0.0.0",
                                                "PrivatePort",
                                                port,
                                                "PublicPort",
                                                at,
                                                "Type",
                                                "tcp")));
        return object(
                "Id", record.id(),
                "Names", List.of("/" + record.name()),
                "Image", record.image(),
                "ImageID", "sha256:" + record.imageId(),
                "Command", String.join(" ", record.command()),
                "Created", record.created(),
                "State", status(look.seen()),
                "Status", status(look.seen()),
                "Labels", record.labels(),
                "Ports", ports);
    }

    static Object exec(final Execs.Exec exec) {
        return object(
                "ID", exec.id(),
                "ContainerID", exec.container(),
                "Running", exec.running(),
                "ExitCode", exec.exitCode(),
                "OpenStdin", false,
                "OpenStdout", true,
                "OpenStderr", true);
    }
}
