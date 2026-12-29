package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Test for {@link InstallablePackages}. */
class InstallablePackagesTest {

    private FakeCommandRunner debian() {
        return new FakeCommandRunner()
                .answering("command -v apt-cache", "")
                .answering("command -v dpkg-query", "")
                .answering(
                        "apt-cache showpkg porelo-agent",
                        """
                        Package: porelo-agent
                        Versions:

                        Reverse Depends:
                        Dependencies:
                        Provides:
                        Reverse Provides:
                        porelo-agent-a 1.2.3
                        porelo-agent-b 0.9.0
                        """)
                .answering(
                        "apt-cache showpkg porelo-transport",
                        """
                        Package: porelo-transport
                        Reverse Provides:
                        porelo-message-transport-local 1.0.0
                        """)
                .answering(
                        "apt-cache showpkg porelo-homeserver",
                        """
                        Package: porelo-homeserver
                        Reverse Provides:
                        porelo-chat-homeserver 0.1.0
                        """)
                .answering(
                        "apt-cache show porelo-chat-homeserver",
                        "Version: 0.1.0\nDescription: The machine's own homeserver for Porelo's conversations\n")
                .answering(
                        "apt-cache show porelo-agent-a",
                        "Version: 1.2.3\nDescription: Agent A inside a Porelo task\n")
                .answering(
                        "apt-cache show porelo-agent-b",
                        "Version: 0.9.0\nDescription: oh-my-pi inside a Porelo task\n")
                .answering(
                        "apt-cache show porelo-message-transport-local",
                        "Version: 1.0.0\nDescription: Carries messages between mailboxes here\n");
    }

    @Test
    void lists_what_the_repository_provides() {
        final FakeCommandRunner runner =
                debian().failing(
                                "dpkg-query -W -f=${Version} porelo-agent-b",
                                1,
                                "no packages found")
                        .answering("dpkg-query -W -f=${Version} porelo-agent-a", "1.2.3")
                        .failing(
                                "dpkg-query -W -f=${Version} porelo-message-transport-local",
                                1,
                                "none")
                        .failing("dpkg-query -W -f=${Version} porelo-chat-homeserver", 1, "none");

        final var found = new InstallablePackages(runner).list();

        assertThat(found)
                .extracting(InstallablePackages.Installable::name)
                .containsExactly(
                        "porelo-agent-a",
                        "porelo-agent-b",
                        "porelo-message-transport-local",
                        "porelo-chat-homeserver");
        // The homeserver a transport's conversation runs on, offered beside it: without it a new
        // machine that chose a chat transport had a first task start that failed for want of one.
        assertThat(found)
                .extracting(InstallablePackages.Installable::kind)
                .as("what a person chooses between, not how it was asked for")
                .containsExactly("agent", "agent", "transport", "homeserver");
        assertThat(found.get(0).installed()).as("what is already here says so").isTrue();
        assertThat(found.get(1).installed()).isFalse();
        assertThat(found.get(0).description()).isEqualTo("Agent A inside a Porelo task");
    }

    /** Where dnf adds a line of its own, an empty one stands between the entries. */
    @ParameterizedTest
    @ValueSource(strings = {"\n", "\n\n"})
    void asks_dnf_for_the_newest_of_each_name_on_a_line_of_its_own(final String end) {
        final String ask = "dnf repoquery --latest-limit=1 --qf ";
        final FakeCommandRunner fedora =
                new FakeCommandRunner()
                        .failing("command -v apt-cache", 1, "")
                        .failing("command -v dpkg-query", 1, "")
                        .answering("command -v dnf", "")
                        .answering("command -v rpm", "")
                        .failing("rpm -q", 1, "")
                        .answering(
                                ask + "%{name}\\n --whatprovides porelo-agent",
                                "porelo-agent-a" + end + "porelo-agent-b" + end)
                        .answering(
                                ask + "%{version}-%{release}|%{summary}\\n porelo-agent-a",
                                "1.0-10|Agent A" + end)
                        .answering(
                                ask + "%{version}-%{release}|%{summary}\\n porelo-agent-b",
                                "2.0-1|Agent B" + end);

        assertThat(new InstallablePackages(fedora).list())
                .containsExactly(
                        new InstallablePackages.Installable(
                                "porelo-agent-a", "agent", "Agent A", false, "1.0-10"),
                        new InstallablePackages.Installable(
                                "porelo-agent-b", "agent", "Agent B", false, "2.0-1"));
    }

    /**
     * A virtual package with several providers cannot be installed by its own name - the package
     * manager asks or refuses - so only real names may reach a person choosing.
     */
    @Test
    void never_offers_the_virtual_name_itself() {
        assertThat(new InstallablePackages(debian()).list())
                .extracting(InstallablePackages.Installable::name)
                .doesNotContain(
                        InstallablePackages.PROVIDES_AGENT, InstallablePackages.PROVIDES_TRANSPORT);
    }

    @Test
    void a_machine_with_no_package_manager_offers_nothing() {
        final FakeCommandRunner bare = new FakeCommandRunner().failing("command -v", 1, "");

        assertThat(new InstallablePackages(bare).list()).isEmpty();
    }
}
