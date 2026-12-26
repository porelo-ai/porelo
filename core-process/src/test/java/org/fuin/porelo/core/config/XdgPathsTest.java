package org.fuin.porelo.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Tests for {@link XdgPaths}. */
class XdgPathsTest {

    private static final Path HOME = at("/home/tester");

    /** An absolute path here: on Windows one with its drive. */
    private static Path at(final String path) {
        return Path.of(path).toAbsolutePath();
    }

    private static XdgPaths paths(Map<String, String> env) {
        final Map<String, String> asked = new HashMap<>(env);
        if (HostSystem.current() != HostSystem.LINUX) {
            // Without it Linux' own folder is named by a number no other system has.
            asked.putIfAbsent("XDG_RUNTIME_DIR", at("/run/user/1").toString());
        }
        return XdgPaths.of(asked::get, HOME, HostSystem.LINUX);
    }

    @Test
    void fallsBackToTheDefaultsWhenNothingIsSet() {

        final XdgPaths paths = paths(Map.of());

        assertThat(paths.config()).isEqualTo(at("/home/tester/.config/porelo"));
        assertThat(paths.data()).isEqualTo(at("/home/tester/.local/share/porelo"));
        assertThat(paths.state()).isEqualTo(at("/home/tester/.local/state/porelo"));
    }

    @Test
    void usesTheEnvironmentWhenItIsSet() {

        final XdgPaths paths =
                paths(
                        Map.of(
                                "XDG_CONFIG_HOME", at("/elsewhere/config").toString(),
                                "XDG_RUNTIME_DIR", at("/run/user/4242").toString()));

        assertThat(paths.config()).isEqualTo(at("/elsewhere/config/porelo"));
        assertThat(paths.runtime()).isEqualTo(at("/run/user/4242/porelo"));
    }

    // Harm: the window and the command keep one account's settings in two places.
    @Test
    void onWindowsTheConfigurationLiesInTheFolderOfThePersonsPrograms() {
        final Map<String, String> env =
                Map.of(
                        "APPDATA",
                        at("/profile/Roaming").toString(),
                        "XDG_CONFIG_HOME",
                        at("/elsewhere").toString());

        assertThat(XdgPaths.of(env::get, HOME, HostSystem.WINDOWS).config())
                .isEqualTo(at("/profile/Roaming/porelo"));
        assertThat(XdgPaths.of(name -> null, HOME, HostSystem.WINDOWS).config())
                .isEqualTo(at("/home/tester/AppData/Roaming/porelo"));
        assertThat(XdgPaths.of(env::get, HOME, HostSystem.MACOS).config())
                .as("on a Mac as on Linux")
                .isEqualTo(at("/elsewhere/porelo"));
    }

    // Harm: no command starts where the system keeps no file about this process.
    @ParameterizedTest
    @EnumSource(names = {"MACOS", "WINDOWS"})
    void withoutARuntimeFolderOfTheSystemOneBelowTheStateIsNamed(final HostSystem system) {
        assertThat(XdgPaths.of(name -> null, HOME, system).runtime())
                .isEqualTo(at("/home/tester/.local/state/porelo/run/porelo"));
    }

    @Test
    void ignoresBlankAndRelativeValues() {

        // The XDG specification says a relative value must be ignored rather than resolved against
        // the working directory.
        final XdgPaths paths =
                paths(
                        Map.of(
                                "XDG_CONFIG_HOME", "  ",
                                "XDG_DATA_HOME", "relative/path"));

        assertThat(paths.config()).isEqualTo(at("/home/tester/.config/porelo"));
        assertThat(paths.data()).isEqualTo(at("/home/tester/.local/share/porelo"));
    }

    @Test
    void resolvesTheRealEnvironmentWithoutFailing() {

        // What current() resolves, which a test's JVM refuses itself. Only names, nothing is
        // opened.
        final XdgPaths paths = XdgPaths.of(System::getenv, XdgPaths.home(System::getenv));

        assertThat(paths.config()).isAbsolute();
        assertThat(paths.runtime()).isAbsolute();
    }
}
