package org.fuin.porelo.app;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.WorkerLimits;
import org.fuin.porelo.gate.review.Completeness;
import org.fuin.porelo.gate.review.ReviewSarif;
import org.fuin.porelo.gate.review.Scanner;
import org.fuin.porelo.gate.review.ScannerReport;
import org.fuin.porelo.gate.review.ScannerTarget;

/** Direct-JVM process fixture; its resource use passes through the production limit wrapper. */
public final class ScannerBudgetChild {
    private static volatile long counter;

    private ScannerBudgetChild() {}

    public static void main(String[] args) throws Throwable {
        WorkerLimits.verify();
        final Map<String, String> options = new HashMap<>();
        for (int i = 2; i < args.length; i += 2) {
            options.put(args[i], args[i + 1]);
        }
        final var target =
                new ScannerTarget(
                        new Scanner(required(options, "--scanner")),
                        required(options, "--import"),
                        required(options, "--repository"),
                        required(options, "--head"),
                        Path.of(required(options, "--root")));
        final var report =
                new ScannerReport(
                        List.of(new ScannerReport.ScanRun(List.of(), 0, Completeness.COMPLETE)));
        new ReviewSarif()
                .scannerPages(
                        target,
                        report,
                        page -> {
                            final String document =
                                    new String(page, java.nio.charset.StandardCharsets.UTF_8);
                            System.out.println(
                                    switch (args[0]) {
                                        case "missing" ->
                                                document.replace(
                                                        "\"porelo/pageCount\":1",
                                                        "\"porelo/pageCount\":2");
                                        // A valid second page of two, sent first.
                                        case "reordered" ->
                                                document.replace(
                                                                "\"porelo/pageCount\":1",
                                                                "\"porelo/pageCount\":2")
                                                        .replace(
                                                                "\"porelo/pageIndex\":0",
                                                                "\"porelo/pageIndex\":1");
                                        default -> document;
                                    });
                        });
        System.out.flush();
        // A parent can inspect the live process's kernel limits before releasing resource use.
        if ("cpu".equals(args[0]) || "memory".equals(args[0])) {
            System.in.read();
        }
        switch (args[0]) {
            case "cpu" -> {
                while (true) {
                    counter++;
                }
            }
            case "memory" -> {
                // malloc, not Arena.allocate: an arena's native memory is reserved against
                // MaxDirectMemorySize, the heap's size by default, whose OutOfMemoryError would
                // end the child before the cgroup does. Every page is touched, so it is resident.
                final Linker linker = Linker.nativeLinker();
                final MethodHandle malloc =
                        linker.downcallHandle(
                                linker.defaultLookup().find("malloc").orElseThrow(),
                                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
                final long chunk = 8L * 1024 * 1024;
                while (true) {
                    final MemorySegment block = (MemorySegment) malloc.invokeExact(chunk);
                    if (block.address() == 0) {
                        System.exit(4);
                    }
                    block.reinterpret(chunk).fill((byte) 1);
                }
            }
            case "sleep" -> Thread.sleep(60_000);
            case "duplicate" ->
                    new ReviewSarif()
                            .scannerPages(
                                    target,
                                    report,
                                    page ->
                                            System.out.println(
                                                    new String(
                                                            page,
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8)));
            case "malformed" -> System.out.println("{secret-canary");
            case "missing", "reordered" -> {}
            case "oversized" -> System.out.println("x".repeat(1024 * 1024 + 1));
            default -> System.exit(3);
        }
    }

    private static String required(Map<String, String> options, String name) {
        return java.util.Objects.requireNonNull(options.get(name));
    }
}
