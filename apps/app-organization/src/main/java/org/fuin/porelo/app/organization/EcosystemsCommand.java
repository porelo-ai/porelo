package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.ecosystem.api.EcosystemRefused;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;

/** Lists the ecosystem adapters this machine can use. */
@Command(
        name = "ecosystems",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Lists installed ecosystem adapters.")
public class EcosystemsCommand extends OrgReading {
    @Override
    Map<String, @Nullable Object> answer(AccountContext machine) throws IOException {
        final Map<String, String> failures = new LinkedHashMap<>();
        final List<InstalledEcosystems.Description> installed =
                InstalledEcosystems.all(machine.paths().adapterRoots(), machine.limits());
        for (final InstalledEcosystems.Description each : installed) {
            final String why = each.refusal() == null ? failure(machine, each) : null;
            if (why != null) failures.put(each.name(), "failed: " + why);
        }
        return Map.of(
                "ecosystems",
                installed.stream()
                        .map(
                                each -> {
                                    final String refusal =
                                            each.refusal() == null
                                                    ? failures.get(each.name())
                                                    : each.refusal();
                                    final Map<String, @Nullable Object> row = new LinkedHashMap<>();
                                    row.put(
                                            "name",
                                            org.fuin.porelo.wire.AdapterWords.shown(each.name()));
                                    row.put(
                                            "path",
                                            org.fuin.porelo.wire.AdapterWords.shown(
                                                    each.executable().toString()));
                                    row.put(
                                            "refusal",
                                            refusal == null
                                                    ? null
                                                    : org.fuin.porelo.wire.AdapterWords.shown(
                                                            refusal));
                                    // A program's own words, made printable and bounded.
                                    if (each.description() != null)
                                        row.putAll(
                                                org.fuin.porelo.wire.AdapterWords.shownMap(
                                                        org.fuin.porelo.app.account.AdapterRows.of(
                                                                each.description())));
                                    return row;
                                })
                        .toList());
    }

    /**
     * Asks an adapter about an empty folder as a first start asks about a checkout, since one that
     * describes itself may still crash there. Any answer will do, that it recognizes nothing too.
     *
     * @return Why it gave none, or {@code null}.
     */
    private static @Nullable String failure(
            final AccountContext machine, final InstalledEcosystems.Description adapter)
            throws IOException {
        final Path folder = Files.createTempDirectory("porelo-ecosystems-");
        try {
            final Path checkout = Files.createDirectory(folder.resolve("checkout"));
            final Path home = Files.createDirectory(folder.resolve("home"));
            EcosystemDetector.INSTALLED.limitedBy(machine.limits()).detect(adapter, checkout, home);
            return null;
        } catch (EcosystemRefused ex) {
            return null;
        } catch (EcosystemException | FunctionNotSupported ex) {
            return EcosystemDetector.whyFailed(ex);
        } finally {
            try (var left = Files.walk(folder)) {
                for (final Path each : left.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(each);
                }
            } catch (IOException | java.io.UncheckedIOException ex) {
                // What an adapter left in a temporary folder never hides the listing.
            }
        }
    }

    @Override
    void text(Map<String, @Nullable Object> answer) {
        if (answer.get("ecosystems") instanceof java.util.List<?> plugins) {
            if (plugins.isEmpty()) line("No ecosystem adapters installed.");
            for (final Object entry : plugins) {
                if (entry instanceof Map<?, ?> plugin) {
                    line(plugin.get("name") + "  " + plugin.get("path"));
                    // One that described itself was not refused: its reason says that it failed.
                    if (plugin.get("refusal") != null)
                        line(
                                (plugin.get("services") == null ? "  refused: " : "  ")
                                        + plugin.get("refusal"));
                    if (plugin.get("services") instanceof java.util.List<?> services) {
                        for (Object each : services) {
                            if (each instanceof Map<?, ?> service) line(serviceLine(service));
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns one service's line: its name, contract, major and minor, and functions, as the daemon
     * answers them; an absent minor is 0.
     *
     * @param service The service's members.
     * @return The line.
     */
    static String serviceLine(final Map<?, ?> service) {
        return "  service: "
                + service.get("name")
                + " "
                + service.get("contract")
                + " "
                + service.get("version")
                + "."
                + (service.get("minor") == null ? "0" : service.get("minor"))
                + " functions: "
                + service.get("functions");
    }
}
