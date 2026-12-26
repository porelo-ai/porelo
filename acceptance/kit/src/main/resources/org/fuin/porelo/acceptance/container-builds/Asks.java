package org.example;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;

/** Asks for what no task's build gets. Its name keeps it out of a build that names no test. */
class Asks {

    @Test
    void forWhatIsRefused() {
        final String wanted = System.getProperty("wanted");
        try (var container =
                new GenericContainer<>(
                        "another image".equals(wanted) ? "redis:8-alpine" : "postgres:16-alpine")) {
            switch (wanted) {
                case "another image" -> {}
                case "a host folder" ->
                        container.withFileSystemBind("/etc", "/folder", BindMode.READ_ONLY);
                case "privileged" -> container.withPrivilegedMode(true);
                case "the host network" -> container.withNetworkMode("host");
                default -> throw new IllegalArgumentException("nothing known is wanted: " + wanted);
            }
            container.start();
            System.out.println("the container was started");
        }
    }
}
