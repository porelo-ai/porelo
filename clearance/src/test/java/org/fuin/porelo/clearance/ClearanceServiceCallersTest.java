package org.fuin.porelo.clearance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.varlink.Allowed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which callers the clearance service answers: its owner alone, at every method it registers. */
class ClearanceServiceCallersTest {

    @Test
    void everyMethodIsTheOwners(@TempDir final Path dir) {
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            final List<String> own =
                    service.varlink().methodNames().stream()
                            .filter(name -> !name.startsWith("org.varlink.service."))
                            .sorted()
                            .toList();
            assertThat(own)
                    .containsExactly(
                            ClearanceService.INTERFACE + ".Report",
                            ClearanceService.INTERFACE + ".Subscribe",
                            ClearanceService.INTERFACE + ".Verdict");
            for (final String name : own) {
                assertThat(service.varlink().allowedOf(name)).as(name).contains(Allowed.OWNER);
            }
            final Allowed none = null;
            assertThatThrownBy(
                            () ->
                                    service.varlink()
                                            .method(
                                                    "Planted",
                                                    none,
                                                    (caller, parameters, replies) -> {}))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(ClearanceService.INTERFACE + ".Planted");
        }
    }
}
