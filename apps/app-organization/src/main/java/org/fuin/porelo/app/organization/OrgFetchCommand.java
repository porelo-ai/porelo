package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.FirstAnswer;
import org.fuin.porelo.core.project.AddressForm;
import org.fuin.porelo.organization.OfflineOrganization;
import org.fuin.porelo.organization.OrganizationException;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Fetches the organization for one host, as root in its follow's own unit: no home, no vault and no
 * person, only the host's own read key, the forge's pinned host key and the pin of its admins.
 */
@Command(
        name = "fetch",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Fetches and checks the organization for one host, against its pin.")
public class OrgFetchCommand extends OrgReading {

    /** Opens the host's reader; replaced by a test, which has no forge to ask. */
    @FunctionalInterface
    interface Fetcher {
        OfflineOrganization open(
                AccountContext context, OrganizationForge organization, FetchAccess access);
    }

    @Option(names = "--host", required = true, description = "The host's name.")
    private String host = "";

    @Option(names = "--settings", required = true, description = "The host's organization.yml.")
    private Path settings = Path.of("");

    @Option(names = "--ssh-key", required = true, description = "The read-only deploy key.")
    private Path sshKey = Path.of("");

    @Option(names = "--known-hosts", required = true, description = "The forge's pinned host key.")
    private Path knownHosts = Path.of("");

    @Option(names = "--pin", required = true, description = "The admin keys, 'login key' a line.")
    private Path pin = Path.of("");

    @Option(names = "--since", description = "The revision taken last.")
    private @Nullable String since;

    /** Replaced by a test, which has no forge to ask. */
    Fetcher fetcher = OrgFetchCommand::real;

    @Override
    Map<String, @Nullable Object> answer(final AccountContext machine) throws IOException {
        if (!host.matches("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")) {
            throw usage("--host is no host's name");
        }
        if (since != null && !since.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw usage("--since is no commit's full name");
        }
        final Set<String> pinned = pins(pin);
        final OrganizationForge organization = organization(settings);
        regular(sshKey, "--ssh-key");
        regular(knownHosts, "--known-hosts");
        final FetchAccess access =
                new HostKey(sshKey, knownHosts)
                        .answeringWithin(FirstAnswer.limit(machine.limits()));
        saying("fetching the organization's repository");
        try {
            return new LinkedHashMap<>(
                    fetcher.open(machine, organization, access)
                            .check(host, pinned, since == null ? "" : since));
        } catch (Refused ex) {
            throw named(ex);
        } catch (OrganizationUnreachable | CommandException ex) {
            // Never a stale state: a host acts on this answer. A forge whose host key does not
            // match the pin ends here as well.
            throw new Refused(Refused.CANNOT_SAY, "the organization cannot be reached", since);
        } catch (OrganizationException ex) {
            // A shallow or unreadable history proves nothing.
            throw new Refused(Refused.REFUSED_STATE, String.valueOf(ex.getMessage()), since);
        }
    }

    @Override
    void text(final Map<String, @Nullable Object> answer) {
        line("Revision: " + answer.get("revision"));
    }

    /** The store for a host: its own read key, and the forge's public list with no credential. */
    static OfflineOrganization real(
            final AccountContext context,
            final OrganizationForge organization,
            final FetchAccess access) {
        requireServed(context, organization);
        return OrganizationKeeping.found()
                .offline(
                        OrganizationKeeping.found()
                                .open(
                                        context.runner(),
                                        organization.repository(),
                                        access,
                                        context.paths().xdg().state().resolve("organization-host")),
                        ForgeServices.directory(
                                context, organization, organization.address(), null));
    }

    private static Refused usage(final String words) {
        return new Refused(Refused.USAGE, words, null);
    }

    static void regular(final Path file, final String option) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw usage(option + " names no regular file");
        }
    }

    /** Reads the pin, whose lines are not printed: a file named wrongly may hold anything. */
    private static Set<String> pins(final Path file) throws IOException {
        regular(file, "--pin");
        final Set<String> pinned = new HashSet<>();
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            final String[] fields = line.strip().split("\\s+", 2);
            try {
                if (fields.length != 2 || !PersonCard.isLogin(fields[0])) {
                    throw usage("--pin holds a line that is not 'login key'");
                }
                pinned.add(PersonCard.fingerprint(fields[1]));
            } catch (CardException ex) {
                throw usage("--pin holds a line that is not 'login key'");
            }
        }
        if (pinned.isEmpty()) {
            throw usage("--pin holds no key");
        }
        return pinned;
    }

    /**
     * Reads the address and the forge's adapter from a host's copy, which is never written.
     * Settings that name a credential of their own are refused: this reaches the repository with
     * the host's read key alone.
     */
    static OrganizationForge organization(final Path file) throws IOException {
        regular(file, "--settings");
        final OrganizationForge organization =
                OrganizationForge.read(
                        Files.readString(file, StandardCharsets.UTF_8), "--settings", true);
        if (AddressForm.isHttps(organization.repository())) {
            throw usage("--settings names an address --ssh-key cannot reach");
        }
        return organization;
    }

    /** Names a host's missing adapter by its package: a host's copy is not changed here. */
    static void requireServed(final AccountContext context, final OrganizationForge organization) {
        OrganizationKeeping.found().requirePrograms(context.runner());
        if (organization.adapter() != null && !organization.served(context)) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    OrgAccess.unserved(organization)
                            + ": install the package porelo-adapter-"
                            + organization.adapter(),
                    null);
        }
    }

    /** Where several adapters fit, says who names one: a host's copy is not changed here. */
    static Refused named(final Refused refused) {
        return refused.forgeAdapters().isEmpty()
                ? refused
                : new Refused(
                        "several installed forge adapters fit the organization's forge ("
                                + String.join(", ", refused.forgeAdapters())
                                + "), and the settings handed to this host name none",
                        refused.forgeAdapters());
    }

    /**
     * The host's read key and the forge's pinned key, for one fetch, and nothing of this account.
     */
    record HostKey(Path key, Path knownHosts) implements FetchAccess {

        @Override
        public Lease lend(final String address) {
            final String command =
                    String.join(
                            " ",
                            List.of(
                                    "ssh",
                                    "-F",
                                    "/dev/null",
                                    "-o",
                                    "IdentitiesOnly=yes",
                                    "-o",
                                    "IdentityAgent=none",
                                    "-o",
                                    "UpdateHostKeys=no",
                                    "-o",
                                    "BatchMode=yes",
                                    "-o",
                                    "StrictHostKeyChecking=yes",
                                    "-o",
                                    "GlobalKnownHostsFile=/dev/null",
                                    "-o",
                                    "UserKnownHostsFile=" + quoted(knownHosts),
                                    "-i",
                                    quoted(key)));
            return new Lease() {
                @Override
                public Map<String, String> environment() {
                    return Map.of("GIT_SSH_COMMAND", command);
                }
            };
        }

        private static String quoted(final Path path) {
            return "'" + path.toString().replace("'", "'\\''") + "'";
        }
    }
}
