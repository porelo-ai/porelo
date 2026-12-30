package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.View;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The layer of a task image that holds what a task's virtual screen needs, for a project that asks
 * for a view.
 */
final class ViewLayer {

    /** What the screen itself needs, as the Debian family names it. */
    private static final List<String> SCREEN =
            List.of(
                    "tigervnc-standalone-server",
                    "openbox",
                    "x11-xkb-utils",
                    "x11-utils",
                    "fonts-dejavu-core");

    private static final List<String> SCREEN_DNF =
            List.of(
                    "tigervnc-server-minimal",
                    "openbox",
                    "setxkbmap",
                    "xdpyinfo",
                    "dejavu-sans-fonts",
                    "dejavu-sans-mono-fonts");

    private static final List<String> SCREEN_APK =
            List.of("tigervnc", "openbox", "setxkbmap", "xdpyinfo", "font-dejavu");

    /** The programs the screen's packages must bring. */
    private static final List<String> SCREEN_PROGRAMS =
            List.of("Xvnc", "openbox", "setxkbmap", "xdpyinfo");

    /** What acts on the screen and takes its picture, as the Debian family names it. */
    private static final List<String> HANDLING = List.of("xdotool", "imagemagick");

    private static final List<String> HANDLING_DNF = List.of("xdotool", "ImageMagick");

    private static final List<String> HANDLING_APK = List.of("xdotool", "imagemagick");

    /** The programs the handling's packages must bring; {@code import} takes the picture. */
    private static final List<String> HANDLING_PROGRAMS = List.of("xdotool", "import");

    private static final String BROWSER = "chromium";

    /** The browser's name on the task's PATH, before the package's own in {@code /usr/bin}. */
    private static final String STARTER = "/usr/local/bin/chromium";

    /** The container is the protection; the browser's own needs rights a task never has. */
    private static final String BROWSER_OPTIONS =
            "--no-sandbox --test-type --disable-dev-shm-usage --no-first-run";

    private static final String DEBIAN_KEYRING = "/usr/share/keyrings/debian-archive-keyring.gpg";

    private static final String DEBIAN_SOURCE = "/etc/apt/sources.list.d/porelo-debian.list";

    private static final String DEBIAN_PREFERENCE = "/etc/apt/preferences.d/porelo-debian.pref";

    private ViewLayer() {}

    /**
     * Returns the packages the layer asks for, as the Debian family names them.
     *
     * @param view The view.
     * @return The names.
     */
    static List<String> tools(final View view) {
        final List<String> tools = new ArrayList<>(SCREEN);
        tools.addAll(HANDLING);
        if (view.browser()) {
            tools.add(BROWSER);
        }
        return tools;
    }

    /**
     * Returns the layer's lines.
     *
     * @param project The project.
     * @param view Its view.
     * @param limits The account's factors.
     * @return A comment and one instruction.
     */
    static List<String> lines(final Project project, final View view, final LimitFactors limits) {
        final List<String> lines = new ArrayList<>();
        lines.add(
                "# The virtual screen this project asks for: its server, a window manager and what");
        lines.add(
                "# sets its keyboard, asks whether it answers, acts on it and takes its picture.");
        if (view.browser()) {
            lines.add("# The browser is the distribution's own. Ubuntu has none that runs in a");
            lines.add(
                    "# container, so there Debian's comes, from a .list file: the apt steps point");
            lines.add("# only .sources files at another mirror, and Debian's address must stay");
            lines.add("# until the browser is installed. Then the file goes.");
        }
        lines.add(Containerfile.aptRun(project));
        lines.add("    if command -v apt-get >/dev/null 2>&1; then \\");
        lines.addAll(apt(project, view, limits));
        lines.add(
                "    elif command -v apk >/dev/null 2>&1; then apk add --no-cache "
                        + packages(SCREEN_APK, HANDLING_APK, view)
                        + "; \\");
        lines.add(
                "    elif command -v dnf >/dev/null 2>&1; then dnf install -y "
                        + packages(SCREEN_DNF, HANDLING_DNF, view)
                        + "; dnf clean all; \\");
        lines.add(
                "    else echo 'porelo: this project asks for a view, and "
                        + project.baseImage()
                        + " has none of apt-get, apk and dnf to install it with' >&2; exit 1; \\");
        lines.add("    fi; \\");
        if (view.browser()) {
            lines.addAll(starter(project));
        }
        lines.addAll(check(project));
        return lines;
    }

    private static String packages(
            final List<String> screen, final List<String> handling, final View view) {
        return String.join(" ", screen)
                + " "
                + String.join(" ", handling)
                + (view.browser() ? " " + BROWSER : "");
    }

    private static List<String> apt(
            final Project project, final View view, final LimitFactors limits) {
        final List<String> lines = new ArrayList<>();
        if (view.browser()) {
            lines.addAll(release());
        }
        lines.add("        porelo_install() { \\");
        lines.addAll(Containerfile.aptFetch(project, "$porelo_packages", limits));
        lines.add("        " + Containerfile.APT_INSTALL + "$porelo_packages; }; \\");
        final String own = packages(SCREEN, HANDLING, new View(false));
        if (view.browser()) {
            lines.add("        if [ -z \"$porelo_suite\" ]; then \\");
            lines.add(
                    "            porelo_packages='"
                            + own
                            + " "
                            + BROWSER
                            + "'; porelo_install; \\");
            lines.add("        else \\");
            lines.add(
                    "            porelo_packages='"
                            + own
                            + " debian-archive-keyring'; porelo_install; \\");
            lines.addAll(debian());
            // With Ubuntu's own libraries in one command: a later libgtk-3-dev replaces Debian's
            // and would remove the browser with them.
            lines.add(
                    "            porelo_packages=\""
                            + BROWSER
                            + "$porelo_beside\"; porelo_install; \\");
            lines.add("            rm -f " + DEBIAN_SOURCE + " " + DEBIAN_PREFERENCE + "; \\");
            // Without Debian's lists apt takes Ubuntu's package of that name, which holds none.
            lines.add(
                    "            [ -x /usr/bin/chromium ] || { echo 'porelo: no browser was installed:"
                            + " it comes from the package archive deb.debian.org, which gave none'"
                            + " >&2; exit 1; }; \\");
            lines.add("        fi; \\");
        } else {
            lines.add("        porelo_packages='" + own + "'; porelo_install; \\");
        }
        lines.add(
                "        " + Containerfile.APT_CLEAN + "; rm -f " + Containerfile.STALLED + "; \\");
        return lines;
    }

    /** Which Debian release an Ubuntu base takes its browser from, before anything is fetched. */
    private static List<String> release() {
        return List.of(
                "        porelo_release=$(. /etc/os-release && echo \"${ID:-} ${VERSION_ID:-}\"); \\",
                "        porelo_suite=; porelo_beside=; \\",
                "        case \"$porelo_release\" in \\",
                "            'ubuntu 24.04') porelo_suite=bookworm; \\",
                "                porelo_beside=' libgtk-3-0t64 libatk-bridge2.0-0t64 libcups2t64 libasound2t64' ;; \\",
                "            'ubuntu 26.04') porelo_suite=trixie ;; \\",
                "            'ubuntu '*) echo \"porelo: this project asks for a view with a browser, and Ubuntu ${porelo_release#ubuntu } has none; 24.04 and 26.04 have one\" >&2; exit 1 ;; \\",
                "        esac; \\");
    }

    /** Debian's archive beside Ubuntu's until the browser is installed, preferred for it alone. */
    private static List<String> debian() {
        return List.of(
                "            printf '%s\\n' \\",
                "                \"deb [signed-by="
                        + DEBIAN_KEYRING
                        + "] http://deb.debian.org/debian $porelo_suite main\" \\",
                "                \"deb [signed-by="
                        + DEBIAN_KEYRING
                        + "] http://deb.debian.org/debian-security $porelo_suite-security main\" \\",
                "                > " + DEBIAN_SOURCE + "; \\",
                "            printf '%s\\n' \\",
                "                'Package: *' 'Pin: release o=Debian' 'Pin-Priority: 100' '' \\",
                "                'Package: chromium*' 'Pin: release o=Debian' 'Pin-Priority: 990' \\",
                "                > " + DEBIAN_PREFERENCE + "; \\");
    }

    /**
     * The starter, naming the package's program by its path. What the base has under the starter's
     * name goes first: written through a link, it would replace the program and call itself.
     */
    private static List<String> starter(final Project project) {
        return List.of(
                "    rm -f " + STARTER + "; porelo_browser=; \\",
                "    for each in /usr/bin/chromium /usr/bin/chromium-browser; do \\",
                "        if [ -z \"$porelo_browser\" ] && [ -x \"$each\" ]; then porelo_browser=$each; fi; done; \\",
                "    [ -n \"$porelo_browser\" ] || { echo 'porelo: the browser installed in "
                        + project.baseImage()
                        + " is neither /usr/bin/chromium nor /usr/bin/chromium-browser' >&2; exit 1; }; \\",
                "    mkdir -p /usr/local/bin; \\",
                "    printf '%s\\n' '#!/bin/sh' \"exec $porelo_browser "
                        + BROWSER_OPTIONS
                        + " \\\"\\$@\\\"\" > "
                        + STARTER
                        + "; \\",
                "    chmod 0755 " + STARTER + "; \\");
    }

    private static List<String> check(final Project project) {
        return List.of(
                "    missing=; \\",
                "    for each in "
                        + String.join(" ", SCREEN_PROGRAMS)
                        + " "
                        + String.join(" ", HANDLING_PROGRAMS)
                        + "; do \\",
                "        command -v \"$each\" >/dev/null 2>&1 || missing=\"$missing $each\"; done; \\",
                "    [ -z \"$missing\" ] || { echo \"porelo: the view's packages brought no$missing\"' in "
                        + project.baseImage()
                        + "' >&2; exit 1; }");
    }
}
