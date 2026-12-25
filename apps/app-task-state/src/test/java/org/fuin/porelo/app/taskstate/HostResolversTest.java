package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link TaskRunner#resolvers}: a line of the host's file read otherwise than the C
 * library reads it has the probe ask, and show closed, a resolver this host does not use.
 */
class HostResolversTest {

    @Test
    void aResolverIsReadWhateverStandsAroundItsAddress() {
        assertThat(
                        TaskRunner.resolvers(
                                List.of(
                                        "# made by a tool",
                                        "nameserver\t10.0.0.1",
                                        "nameserver   10.0.0.2  ",
                                        "nameserver 10.0.0.3 # the office's",
                                        "nameserver 10.0.0.4;old",
                                        "nameserver 10.0.0.1",
                                        "search example.org")))
                .containsExactly("10.0.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4");
    }

    @Test
    void aPublicResolverStandsInWhereATaskCouldSendToNone() {
        assertThat(
                        TaskRunner.resolvers(
                                List.of(
                                        "nameserver 127.0.0.53",
                                        "nameserver fd00::1",
                                        "nameserver",
                                        "nameservers 10.0.0.9",
                                        "#nameserver 10.0.0.9")))
                .containsExactly("8.8.8.8");
    }
}
