package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class GvisorPinTest {
    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    @Test
    void programAndScriptNameTheSameReleases() throws Exception {
        final String script = Files.readString(ROOT.resolve("dist/dist-setup/porelo-gvisor.sh"));
        final String program =
                Files.readString(
                        ROOT.resolve(
                                "apps/app-base/src/main/java/org/fuin/porelo/app/base/GvisorInstallation.java"));
        for (String pin : new String[] {"RELEASE", "OLDEST"}) {
            final var matcher = Pattern.compile("(?m)^" + pin + "=([^\\n]+)$").matcher(script);
            assertThat(matcher.find()).as("script pin %s", pin).isTrue();
            assertThat(program)
                    .contains(
                            "public static final String "
                                    + pin
                                    + " = \""
                                    + matcher.group(1)
                                    + "\";");
        }
    }

    @Test
    void packagesShipTheScriptAsRootExecutable() throws Exception {
        final String deb = Files.readString(ROOT.resolve("dist/dist-deb/pom.xml"));
        final String rpm = Files.readString(ROOT.resolve("dist/dist-rpm/pom.xml"));
        assertThat(deb)
                .containsPattern(
                        "(?s)<src>[^<]*porelo-gvisor.sh</src>.*?<filemode>755</filemode>\\s*<user>root</user>\\s*<group>root</group>");
        assertThat(rpm)
                .containsPattern(
                        "(?s)<name>[^<]*porelo-gvisor.sh</name>\\s*<file>[^<]*porelo-gvisor.sh</file>\\s*<mode>0755</mode>\\s*<user>root</user>\\s*<group>root</group>");
        assertThat(Files.readString(ROOT.resolve("dist/dist-deb/src/deb/control/control")))
                .contains("porelo-host-collection (<< 0.5.14~)");
    }
}
