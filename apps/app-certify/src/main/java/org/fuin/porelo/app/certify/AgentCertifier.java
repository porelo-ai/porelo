package org.fuin.porelo.app.certify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.jspecify.annotations.Nullable;

/**
 * Certifies a task's key with the person's key through their own agent, as {@code ssh-keygen -s
 * <their key>.pub -U} does: the private key stays in the agent, and no key file is read. A key of a
 * stock is certified with the release the person chose signed in, as the extension {@value
 * KeyRelease#EXTENSION}.
 */
public final class AgentCertifier implements TaskCertification.Certifier {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withZone(ZoneOffset.UTC);

    private final String personKey;

    private final Path agent;

    private final String program;

    private final org.fuin.porelo.wire.LimitFactors limits;

    private final @org.jspecify.annotations.Nullable KeyRelease release;

    /**
     * How far back a certificate starts, for a clock a little behind on the side that checks. A
     * protocol value, no time limit: that side runs under another account, so no factor scales it.
     */
    static final java.time.Duration BACKDATE = java.time.Duration.ofSeconds(60);

    /** How long the agent may take to certify. */
    static final java.time.Duration PATIENCE = java.time.Duration.ofSeconds(60);

    /**
     * Constructor.
     *
     * @param personKey The person's public key, {@code ssh-ed25519 AAAA...}, which the agent holds.
     * @param agent The agent's socket.
     * @param limits The account's time factors.
     */
    public AgentCertifier(String personKey, Path agent, org.fuin.porelo.wire.LimitFactors limits) {
        this(personKey, agent, "ssh-keygen", limits, null);
    }

    /**
     * Constructor for the keys of a stock, each certified with a release.
     *
     * @param personKey The person's public key, {@code ssh-ed25519 AAAA...}, which the agent holds.
     * @param agent The agent's socket.
     * @param limits The account's time factors.
     * @param release What the keys are released for, signed into each certificate, or {@code null}
     *     for none.
     */
    public AgentCertifier(
            String personKey,
            Path agent,
            org.fuin.porelo.wire.LimitFactors limits,
            @org.jspecify.annotations.Nullable KeyRelease release) {
        this(personKey, agent, "ssh-keygen", limits, release);
    }

    /**
     * Constructor naming the program for a task's own key; a test has an older one stand in.
     *
     * @param personKey The person's public key, which certifies.
     * @param agent The agent's socket, which holds its private half.
     * @param program What signs, as {@code ssh-keygen} does.
     * @param limits The account's time factors.
     */
    public AgentCertifier(
            String personKey,
            Path agent,
            String program,
            org.fuin.porelo.wire.LimitFactors limits) {
        this(personKey, agent, program, limits, null);
    }

    /**
     * Constructor naming the program; a test has an older one stand in.
     *
     * @param personKey The person's public key, which certifies.
     * @param agent The agent's socket, which holds its private half.
     * @param program What signs, as {@code ssh-keygen} does.
     * @param limits The account's time factors.
     * @param release What a stock's key is released for, or {@code null} for a task's own key.
     */
    public AgentCertifier(
            String personKey,
            Path agent,
            String program,
            org.fuin.porelo.wire.LimitFactors limits,
            @org.jspecify.annotations.Nullable KeyRelease release) {
        this.personKey = personKey;
        this.agent = agent;
        this.program = program;
        this.limits = limits;
        this.release = release;
    }

    @Override
    public String certify(String key, String principal, String keyId, Instant validBefore) {
        final Path dir;
        try {
            dir = Files.createTempDirectory("porelo-certify-");
        } catch (IOException ex) {
            throw new TaskCertification.Refused(
                    "no place to certify the task's key: " + ex.getMessage());
        }
        try {
            final Path ca = dir.resolve("person.pub");
            final Path task = dir.resolve("task.pub");
            Files.writeString(ca, personKey + "\n", StandardCharsets.US_ASCII);
            Files.writeString(task, key + "\n", StandardCharsets.US_ASCII);
            // Back a while, for a clock that is a little behind on the side that checks.
            // Both in UTC by the environment: a time ending in Z is refused before OpenSSH 9.1.
            final String window =
                    WHEN.format(Instant.now().minus(BACKDATE)) + ":" + WHEN.format(validBefore);
            final java.util.List<String> command =
                    new java.util.ArrayList<>(
                            java.util.List.of(
                                    program,
                                    "-q",
                                    "-s",
                                    ca.toString(),
                                    "-U",
                                    "-I",
                                    keyId,
                                    "-n",
                                    principal,
                                    "-V",
                                    window));
            if (release != null) {
                command.add("-O");
                command.add("extension:" + KeyRelease.EXTENSION + "=" + release.value());
            }
            command.add(task.toString());
            final ProcessBuilder builder =
                    new ProcessBuilder(BoundedPrograms.held(command)).redirectErrorStream(true);
            builder.environment().put("SSH_AUTH_SOCK", agent.toString());
            builder.environment().put("TZ", "UTC");
            final Process process = builder.start();
            final String said =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(limits.machines(PATIENCE).toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new TaskCertification.Refused(
                        "the agent did not certify the task's key in time");
            }
            if (process.exitValue() != 0) {
                throw new TaskCertification.Refused(
                        "the agent at "
                                + agent
                                + " did not certify the task's key with "
                                + org.fuin.porelo.vault.PersonCard.fingerprint(personKey)
                                + ": "
                                + said.strip().replaceAll("[\\p{Cc}\\p{Cf}]", "?"));
            }
            return Files.readString(dir.resolve("task-cert.pub"), StandardCharsets.US_ASCII)
                    .strip();
        } catch (IOException ex) {
            throw new TaskCertification.Refused(
                    "the task's key could not be certified: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TaskCertification.Refused("interrupted while certifying the task's key");
        } finally {
            try (var files = Files.list(dir)) {
                for (final Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
                Files.deleteIfExists(dir);
            } catch (IOException ex) {
                // Public keys only; nothing secret is left behind.
            }
        }
    }

    /** How long the agent may take to list its keys. */
    static final java.time.Duration LISTING = java.time.Duration.ofSeconds(10);

    /**
     * The first of the keys that the agent holds, or with {@code null} its first Ed25519 key;
     * {@code null} when it holds none. The agent's answer is waited for {@link #LISTING} under the
     * account's {@code machines} factor.
     */
    public static @Nullable String held(
            Path agent, @Nullable List<String> keys, org.fuin.porelo.wire.LimitFactors limits) {
        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(BoundedPrograms.held(List.of("ssh-add", "-L")))
                            .redirectErrorStream(false);
            builder.environment().put("SSH_AUTH_SOCK", agent.toString());
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            final Process process = builder.start();
            final String listed =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            if (!process.waitFor(limits.machines(LISTING).toMillis(), TimeUnit.MILLISECONDS)
                    || process.exitValue() != 0) {
                process.destroyForcibly();
                return null;
            }
            for (final String line : listed.lines().toList()) {
                final String[] fields = line.strip().split(" ");
                if (fields.length >= 2
                        && (keys == null
                                ? fields[0].equals("ssh-ed25519")
                                : keys.contains(fields[0] + " " + fields[1]))) {
                    return fields[0] + " " + fields[1];
                }
            }
            return null;
        } catch (IOException ex) {
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
