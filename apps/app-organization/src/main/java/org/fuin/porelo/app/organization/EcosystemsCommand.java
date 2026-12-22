package org.fuin.porelo.app.organization;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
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
    Map<String, @Nullable Object> answer(PoreloContext machine) {
        return Map.of(
                "ecosystems",
                InstalledEcosystems.all(machine.paths().adapterRoots(), machine.limits()).stream()
                        .map(
                                each -> {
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
                                            each.refusal() == null
                                                    ? null
                                                    : org.fuin.porelo.wire.AdapterWords.shown(
                                                            each.refusal()));
                                    // A program's own words, made printable and bounded.
                                    if (each.description() != null)
                                        row.putAll(
                                                org.fuin.porelo.wire.AdapterWords.shownMap(
                                                        org.fuin.porelo.app.base.AdapterRows.of(
                                                                each.description())));
                                    return row;
                                })
                        .toList());
    }

    @Override
    void text(Map<String, @Nullable Object> answer) {
        if (answer.get("ecosystems") instanceof java.util.List<?> plugins) {
            if (plugins.isEmpty()) line("No ecosystem adapters installed.");
            for (final Object entry : plugins) {
                if (entry instanceof Map<?, ?> plugin) {
                    line(plugin.get("name") + "  " + plugin.get("path"));
                    if (plugin.get("refusal") != null) line("  refused: " + plugin.get("refusal"));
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
