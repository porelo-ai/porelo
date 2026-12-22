package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.feature.FeatureHolder;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Prints every installed feature, or the one named, with every process that holds it and why. */
@Command(
        name = "holders",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = {
            "Shows who holds each installed feature, or the one named, and why.",
            "A holder is each process that holds the feature's lock, with its record where it"
                    + " wrote one. Exit 64 for a name that is no feature's; 69 when the locks"
                    + " cannot be checked."
        })
public class FeatureHoldersCommand implements Callable<Integer> {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<feature>",
            description = "One feature, such as matrix, forge, kvm, vm-pool or filter.")
    private @Nullable String feature;

    @Option(names = "--json", description = "Writes the holders as one JSON object.")
    private boolean json;

    @Spec private CommandSpec spec;

    private final FeatureLocks locks;

    /** For the command line: the machine's feature locks. */
    public FeatureHoldersCommand() {
        this(FeatureLocks.system());
    }

    FeatureHoldersCommand(FeatureLocks locks) {
        this.locks = locks;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final String named = feature;
        if (named != null && !Features.NAME.matcher(named).matches()) {
            err.println("porelo: no feature is named " + named);
            err.flush();
            return 64;
        }
        final List<Map<String, @Nullable Object>> features = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        try {
            for (final String name : named == null ? locks.installed() : List.of(named)) {
                final Optional<List<FeatureHolder>> holders = locks.holders(name);
                final Map<String, @Nullable Object> entry = new LinkedHashMap<>();
                entry.put("feature", name);
                entry.put("installed", holders.isPresent());
                entry.put(
                        "holders",
                        holders.orElse(List.of()).stream().map(FeatureHolder::json).toList());
                features.add(entry);
                if (holders.isEmpty()) lines.add(name + ": not installed");
                else if (holders.get().isEmpty()) lines.add(name + ": nobody holds it");
                else {
                    lines.add(name + ": held by");
                    holders.get().forEach(holder -> lines.add("  " + holder.line()));
                }
            }
        } catch (IOException | IllegalArgumentException ex) {
            err.println("porelo: cannot check the feature locks: " + ex.getMessage());
            err.flush();
            return Features.CANNOT_CHECK;
        }
        if (json) {
            final Map<String, @Nullable Object> document = new LinkedHashMap<>();
            document.put("version", 1L);
            document.put("features", features);
            out.println(Json.write(document));
        } else if (lines.isEmpty()) out.println("No feature is installed.");
        else lines.forEach(out::println);
        out.flush();
        return 0;
    }
}
