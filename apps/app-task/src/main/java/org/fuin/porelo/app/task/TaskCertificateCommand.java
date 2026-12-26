package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.certify.Printable;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.TaskCertificateRecords;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.SshCertificate;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Traces a task key to its certificate: which task it signed for, who vouched for it and while.
 *
 * <p>A signature by a task's plain key names only the key's fingerprint. What this machine kept
 * answers first; on a host whose persons start tasks, the host's own record answers the rest, and
 * an answer about another key is not believed. A key of a stock shows what it was released for and
 * the words for the work beside its purpose, read from the certificate the record holds, so a
 * record a host made before releases were shown shows them too.
 */
@CommandLine.Command(
        name = "certificate",
        mixinStandardHelpOptions = true,
        description = "Says which task a key signed for, and who certified it.")
public class TaskCertificateCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "FINGERPRINT",
            description = "The task key's fingerprint, SHA256:...")
    private String fingerprint;

    @Option(names = "--json", description = "Answer one JSON object.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;
    private @Nullable HostPerson host;

    /** Package-local fixtures supply an installed helper with their own host paths. */
    void setHost(HostPerson host) {
        this.host = host;
    }

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (!fingerprint.matches("SHA256:[A-Za-z0-9+/]{43}")) {
            err.println("porelo: " + fingerprint + " is not a key fingerprint, SHA256:...");
            err.flush();
            return 64;
        }
        Map<String, Object> record = new TaskCertificateRecords(context).find(fingerprint);
        if (record == null) {
            final Object answer;
            try {
                answer = fromHost();
            } catch (HostPerson.Refused ex) {
                err.println("porelo: " + ex.getMessage());
                err.flush();
                return ex.code();
            } catch (IllegalArgumentException ex) {
                err.println("porelo: the host answered for another key, or not as a record");
                err.flush();
                return 70;
            }
            if (answer == null) {
                err.println("porelo: no certificate is kept for " + fingerprint);
                err.flush();
                return 66;
            }
            @SuppressWarnings("unchecked")
            final Map<String, Object> hosts = (Map<String, Object>) answer;
            record = hosts;
        }
        final Map<String, Object> release = release(record, fingerprint);
        if (json) {
            final Map<String, Object> shown = new LinkedHashMap<>(record);
            if (!release.isEmpty()) {
                shown.put("release", release);
            }
            out.println(Json.write(shown));
        } else {
            for (final var entry : record.entrySet()) {
                out.printf("%-13s %s%n", entry.getKey(), entry.getValue());
            }
            for (final var entry : release.entrySet()) {
                final Object value = entry.getValue();
                out.printf(
                        "%-13s %s%n",
                        entry.getKey(),
                        value instanceof List<?> names
                                ? String.join(", ", names.stream().map(String::valueOf).toList())
                                : value);
            }
        }
        out.flush();
        return 0;
    }

    /**
     * What the certificate a record holds releases its key for, its text made printable: empty for
     * a key certified without a release, or a record whose certificate does not read. A certificate
     * that certifies another key than the one asked about shows no release, only that it is not
     * this key's.
     */
    private static Map<String, Object> release(
            final Map<String, Object> record, final String fingerprint) {
        final Map<String, Object> release = new LinkedHashMap<>();
        if (!(record.get("certificate") instanceof String line)) {
            return release;
        }
        final SshCertificate certificate;
        try {
            certificate = SshCertificate.read(line);
        } catch (CardException ex) {
            return release;
        }
        if (!certificate.fingerprint().equals(fingerprint)) {
            release.put("notShown", "the record's certificate certifies another key");
            return release;
        }
        final java.util.Optional<KeyRelease> read;
        try {
            read = KeyRelease.of(certificate);
        } catch (IllegalArgumentException ex) {
            release.put("unreadable", Printable.text(String.valueOf(ex.getMessage())));
            return release;
        }
        read.ifPresent(
                each -> {
                    release.put("purpose", Printable.text(each.purpose()));
                    release.put("work", Printable.text(each.work()));
                    release.put("repositories", each.repositories());
                    release.put("wholeProject", each.projectReads());
                });
        return release;
    }

    /**
     * The host's record of the key, or {@code null} when it keeps none or is no host.
     *
     * @throws IllegalArgumentException If it answered something else than a record of this key.
     */
    private @Nullable Object fromHost() {
        final HostPerson supplied = host;
        return (supplied == null ? new HostPerson(context) : supplied).show(fingerprint);
    }
}
