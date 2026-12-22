package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** Tests for what {@link BuildMain} prints in {@code describe} mode. */
class BuildMainDescribeTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(final BuildReader reader, final String... arguments) {
        return BuildMain.execute(
                reader,
                arguments,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void printsTheAdaptersDescribeAsTheContractCarriesIt() {
        assertThat(run(new FakeReviewReader(), "describe")).isZero();

        final Object printed = Json.parseExact(out.toString(StandardCharsets.UTF_8));
        assertThat(printed).isInstanceOf(Map.class);
        assertThat(AdapterDescription.parse(castMap(printed), "fake"))
                .as("the same describe the socket answers")
                .isEqualTo(new FakeReviewReader().describe());
        assertThat(castMap(printed)).doesNotContainKeys("protocolVersion", "forge");
    }

    @Test
    void refusesToPrintADescribePorelosContractsDoNotAccept() {
        final BuildReader fake = new FakeReader();
        final BuildReader wrong =
                new BuildReader() {
                    @Override
                    public String head(final Target target, final String branch) {
                        return fake.head(target, branch);
                    }

                    @Override
                    public Build build(
                            final Target target, final String commit, final Build.Logs logs) {
                        return fake.build(target, commit, logs);
                    }

                    @Override
                    public AdapterDescription describe() {
                        return AdapterDescription.of(
                                "fake",
                                List.of(),
                                new AdapterDescription.Service(
                                        "build",
                                        "Build",
                                        2,
                                        List.of("read-status"),
                                        List.of("token")));
                    }
                };
        assertThat(run(wrong, "describe")).isEqualTo(70);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("fake")
                .contains("Build 2.0; this Porelo serves Build 4.0");
    }

    private static Map<String, Object> castMap(final Object value) {
        final Map<String, Object> copy = new LinkedHashMap<>();
        ((Map<?, ?>) value).forEach((key, member) -> copy.put(String.valueOf(key), member));
        return copy;
    }
}
