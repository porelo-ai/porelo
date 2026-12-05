package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.fuin.porelo.core.process.WorkerLimits;
import org.fuin.porelo.gate.review.ReviewSarif;
import org.fuin.porelo.gate.review.Scanner;
import org.fuin.porelo.gate.review.ScannerRefused;
import org.fuin.porelo.gate.review.ScannerSarifImport;
import org.fuin.porelo.gate.review.ScannerTarget;

/** The hidden process entry: kernel verification, raw stdin projection, profile-only stdout. */
public final class ScannerImportWorker {
    /** Hidden argv token, dispatched before normal application context initialization. */
    public static final String MODE = "_sarif-import-worker";

    private ScannerImportWorker() {}

    /** Runs the worker with fixed, non-excerpt diagnostics and no application services. */
    public static int run(
            String[] arguments, InputStream input, OutputStream output, PrintStream error) {
        try {
            WorkerLimits.verify();
        } catch (IOException | RuntimeException ex) {
            error.println("limits");
            return 70;
        }
        return serve(arguments, input, output, error);
    }

    /**
     * Projects the report once the limits are verified. A {@link PrintStream} swallows a failed
     * write and only remembers it, so a page that did not reach the parent ends the worker as an
     * output failure rather than as success.
     */
    static int serve(
            String[] arguments, InputStream input, OutputStream output, PrintStream error) {
        final ScannerTarget target;
        try {
            final Map<String, String> options = new HashMap<>();
            if (arguments.length != 13 || !MODE.equals(arguments[0])) {
                throw new IllegalArgumentException();
            }
            for (int i = 1; i < arguments.length; i += 2) {
                if (options.put(arguments[i], arguments[i + 1]) != null) {
                    throw new IllegalArgumentException();
                }
            }
            if (!options.keySet()
                            .equals(
                                    java.util.Set.of(
                                            "--import",
                                            "--scanner",
                                            "--repository",
                                            "--head",
                                            "--root",
                                            "--protocol"))
                    || !"1".equals(options.get("--protocol"))) {
                throw new IllegalArgumentException();
            }
            target =
                    new ScannerTarget(
                            new Scanner(required(options, "--scanner")),
                            required(options, "--import"),
                            required(options, "--repository"),
                            required(options, "--head"),
                            Path.of(required(options, "--root")));
        } catch (RuntimeException ex) {
            error.println("arguments");
            return 64;
        }
        try {
            final var report = ScannerSarifImport.read(input, target.root());
            new ReviewSarif()
                    .scannerPages(
                            target,
                            report,
                            page -> {
                                try {
                                    output.write(page);
                                    output.write('\n');
                                } catch (IOException ex) {
                                    throw new UncheckedIOException(ex);
                                }
                            });
            output.flush();
            if (output instanceof PrintStream printed && printed.checkError()) {
                throw new IOException("worker output failed");
            }
            return 0;
        } catch (ScannerRefused ex) {
            error.println(ex.getMessage());
            return 65;
        } catch (IOException | RuntimeException ex) {
            error.println("output");
            return 70;
        }
    }

    private static String required(Map<String, String> options, String key) {
        final String value = options.get(key);
        if (value == null) {
            throw new IllegalArgumentException();
        }
        return value;
    }
}
