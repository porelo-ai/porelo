package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The describe contract as an image reads it: built with porelo-wire-adapter's own metadata and
 * nobody else's, the description is in the image. The name is put together at run time, so the
 * builder cannot find the resource on its own.
 */
class NativeAdapterProtocolTest {

    @Test
    void theImageReadsTheDescribeDescription() throws IOException {
        final String name = String.join("", AdapterProtocol.INTERFACE, ".varlink");
        try (InputStream in = AdapterProtocol.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .contains("interface " + AdapterProtocol.INTERFACE)
                    .contains("type Service (");
        }
    }
}
