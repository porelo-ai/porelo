package org.fuin.porelo.app.gate;

import java.time.Duration;
import java.util.List;

/**
 * A class that hands the worker a command of its own, as no production class may; it lies in the
 * worker's package, where the constructor that takes a command can be reached.
 */
public final class PlantedCommandHand {

    private PlantedCommandHand() {}

    static ScannerImportRun worker() {
        return new ScannerImportRun(List.of("/usr/bin/true"), Duration.ofSeconds(1));
    }
}
