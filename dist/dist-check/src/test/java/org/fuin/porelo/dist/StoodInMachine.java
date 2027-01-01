package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A folder that stands for a Debian machine, with programs that do in it what the real ones do, so
 * that the setup script runs for real without root and without touching the machine the tests run
 * on.
 */
final class StoodInMachine {

    private static final Path ROOT = Path.of("../..");

    /** How every line of the script's own begins. */
    static final String HEAD = "{\"v\":1,\"by\":\"porelo-setup\",\"kind\":";

    private final Path machine;

    private final ScriptEnvironment environment;

    private String shell = "sh";
    private String out = "";

    private String err = "";

    StoodInMachine(final Path machine) throws IOException {
        this.machine = machine;
        environment = new ScriptEnvironment(machine);
        for (final String folder : List.of("etc", "bin", "systemd", "linger")) {
            Files.createDirectories(machine.resolve(folder));
        }
        write("etc/os-release", "ID=debian\nPRETTY_NAME=\"Debian\"\n");
        write(
                "etc/passwd",
                "root:x:0:0::/root:/bin/sh\nzoe:x:1000:1000::" + machine + "/home/zoe:/bin/sh\n");
        write("etc/group", "root:x:0:\nzoe:x:1000:\n");
        write("etc/shadow", "");
        write("etc/subuid", "");
        write("etc/subgid", "");
        // Two of the parts are there before; the others and what they bring along are not.
        write("packages", "curl\nca-certificates\n");
        final String root = "R='" + machine + "'\n";
        program(
                "dpkg-query",
                root
                        + "for last; do :; done\n"
                        + "case \"$*\" in\n"
                        + "*Architecture*) sed 's/.*/ii |&|amd64/' \"$R/packages\" ;;\n"
                        + "*Provides*) sed 's/.*/ii |/' \"$R/packages\" ;;\n"
                        + "*) grep -qx -e \"$last\" \"$R/packages\" || exit 1\n"
                        + "case \"$*\" in *Status*) printf 'ii ' ;; *) printf 1.0 ;; esac ;;\nesac\n");
        // A new package brings one more along; curl is raised by the trial run, never new.
        program(
                "apt-get",
                root
                        + "echo \"$*\" >> \"$R/called\"\n"
                        + "case \"$*\" in *update*) exit 0 ;; esac\n"
                        + "case \"$*\" in *purge*) rm -rf \"$R/usr/share/porelo\"\n"
                        + "[ ! -e \"$R/purge-ends-by\" ] || kill -\"$(cat \"$R/purge-ends-by\")\" \"$PPID\"\n"
                        + "[ ! -e \"$R/purge-fails\" ] || exit 100\n"
                        + "for each; do sed -i \"/^$each\\$/d\" \"$R/packages\"; done; exit 0 ;; esac\n"
                        + "[ ! -e \"$R/apt-fails\" ] || { echo 'E: no such package' >&2; exit 100; }\n"
                        + "new=\n"
                        + "for each; do case \"$each\" in -* | install | *::*) ;; *) new=\"$new $each lib$each\" ;; esac; done\n"
                        + "case \"$*\" in\n"
                        + "*' -s '*) echo 'Inst curl [1.0] (1.1 here [amd64])'\n"
                        + "for each in $new; do echo \"Inst $each (1.0 here [amd64])\"; done ;;\n"
                        + "*) cp \"$R/record/added.jsonl\" \"$R/record-at-install\"\n"
                        + "[ ! -e \"$R/install-ends-by\" ] || kill -\"$(cat \"$R/install-ends-by\")\" \"$PPID\"\n"
                        // One line for each download that fails before one gets through.
                        + "if [ -s \"$R/downloads-fail\" ]; then sed -i 1d \"$R/downloads-fail\"\n"
                        + "echo 'E: Failed to fetch marker' >&2; exit 100; fi\n"
                        + "for each in $new; do echo \"$each\" >> \"$R/packages\"; done ;;\nesac\n");
        program(
                "apt-cache",
                "case \"$*\" in *podman*) echo '  Candidate: 5.4' ;; *) echo '  Candidate: 1.0 porelo-dist-deb' ;; esac\n");
        program("curl", "exit 0\n");
        program(
                "gpg",
                "case \"$*\" in\n"
                        + "*show-keys*) echo 'fpr:::::::::BF27A2FA637F505CAFBE431768D19D175D904415:' ;;\n"
                        + "*) for last; do :; done; : > \"$last\" ;;\nesac\n");
        program(
                "id",
                root
                        + "for last; do :; done\n"
                        + "case \"$*\" in -u) echo 0; exit 0 ;; esac\n"
                        + "awk -F: -v n=\"$last\" '$1 == n { print $3; f = 1 } END { exit !f }' \"$R/etc/passwd\"\n");
        program(
                "getent",
                root
                        + "[ \"$*\" != group ] || exec cat \"$R/etc/group\"\n"
                        + "[ \"$1\" != shadow ] || exec grep -e \"^$2:\" \"$R/etc/shadow\"\n"
                        + "[ \"$1\" = passwd ] || exit 2\n"
                        + "[ $# -gt 1 ] || exec cat \"$R/etc/passwd\" \"$R/directory\"\n"
                        + "awk -F: -v n=\"$2\" '$1 == n || $3 == n { print; f = 1 } END { exit f ? 0 : 2 }' \"$R/etc/passwd\"\n");
        // Every home here is one uid's; the machine's own list says whose it is.
        program(
                "stat",
                root
                        + "for last; do :; done\n"
                        + "case \"$*\" in *%u\\ --\\ *) awk -F: -v h=\"$last\" '$6 == h { print $3; f = 1 } END { exit !f }' \"$R/etc/passwd\" && exit 0 ;; esac\n"
                        + "PATH=/usr/bin:/bin exec stat \"$@\"\n");
        program(
                "useradd",
                root
                        + "echo \"useradd $*\" >> \"$R/called\"\n"
                        + "[ ! -e \"$R/useradd-fails\" ] || exit 1\n"
                        + "while [ $# -gt 1 ]; do [ \"$1\" != -u ] || uid=$2; shift; done\n"
                        + "mkdir -p \"$R/home/$1/.local/share/porelo\"\n"
                        + "echo \"$1:x:$uid:$uid::$R/home/$1:/bin/bash\" >> \"$R/etc/passwd\"\n");
        program(
                "usermod",
                root
                        + "echo \"usermod $*\" >> \"$R/called\"\n"
                        + "case $1 in --add-subuids) f=subuid ;; --add-subgids) f=subgid ;; \n"
                        + "--del-subuids) sed -i \"/^$3:${2%-*}:/d\" \"$R/etc/subuid\"; exit ;;\n"
                        + "--del-subgids) sed -i \"/^$3:${2%-*}:/d\" \"$R/etc/subgid\"; exit ;;\n"
                        + "*) exit 9 ;; esac\n"
                        + "echo \"$3:${2%-*}:$((${2#*-} - ${2%-*} + 1))\" >> \"$R/etc/$f\"\n");
        program(
                "loginctl",
                root
                        + "case $1 in\n"
                        + "enable-linger) : > \"$R/linger/$2\" ;;\n"
                        + "disable-linger) echo \"loginctl $*\" >> \"$R/called\"; rm \"$R/linger/$2\" ;;\n"
                        + "terminate-user) ;;\n"
                        + "*) [ -e \"$R/linger/$2\" ] && echo Linger=yes ;;\nesac\n");
        program(
                "userdel",
                root
                        + "echo \"userdel $*\" >> \"$R/called\"\n"
                        + "rm -r \"$R/home/${2:?}\"\n"
                        + "sed -i \"/^$2:/d\" \"$R/etc/passwd\" \"$R/etc/subuid\" \"$R/etc/subgid\"\n");
        program("systemctl", "exit 0\n");
        // Not on every system, so the script must do without it.
        program("pgrep", "exit 127\n");
        Files.createDirectories(machine.resolve("processes/1"));
        write("processes/1/status", "Name:\tinit\nState:\tS (sleeping)\nUid:\t0\t0\t0\t0\n");
        // A package 'keeps-<name>' that is there and not among those named needs <name>.
        program(
                "dpkg",
                root
                        + "bad=0\n"
                        + "for each; do case $each in --*) continue ;; esac\n"
                        + "if grep -qx \"keeps-$each\" \"$R/packages\"; then bad=1\n"
                        + "echo \"dpkg: dependency problems prevent removal of $each:\"\n"
                        + "echo \" keeps-$each depends on $each.\"\n"
                        + "echo \"dpkg: error processing package $each (--purge):\"\n"
                        + "echo ' dependency problems - not removing'; fi\n"
                        + "if grep -qx \"$each\" \"$R/protected\"; then bad=1\n"
                        + "echo \"dpkg: error processing package $each (--purge):\"\n"
                        + "echo ' this is a protected package; it should not be removed'; fi\n"
                        + "done; exit $bad\n");
        // Runs what an account runs, as whoever runs the tests.
        program("runuser", "shift 3\nexec \"$@\"\n");
        programAt(
                "porelo",
                root
                        + "echo \"$USER: porelo $*\" >> \"$R/called\"\n"
                        + "case \"$*\" in\n"
                        + "*--json) [ -e \"$R/said-$USER\" ] && exec cat \"$R/said-$USER\"\n"
                        + "[ ! -e \"$R/fails-$USER\" ] || exit 1\n"
                        + "printf '{\"v\":1,\"blocks\":[],\"lost\":[{\"kind\":\"vault\",\"account\":\"%s\"}],\"goes\":[],\"stays\":[],\"undo\":[]}\\n' \"$USER\" ;;\n"
                        + "*) [ ! -e \"$R/ends-$USER\" ] || exit \"$(cat \"$R/ends-$USER\")\"\n"
                        + "rm -r \"$HOME/.local/share/porelo\" ;;\nesac\n");
        write("cgroup", "0::/system.slice/ssh.service\n");
        write("mounts", "");
        write("protected", "");
        // Accounts only a directory service knows, which no file of the machine names.
        write("directory", "");
    }

    /** What the last run wrote on standard output. */
    String out() {
        return out;
    }

    /** What the last run wrote on standard error. */
    String err() {
        return err;
    }

    /** A path in the machine. */
    Path resolve(final String path) {
        return machine.resolve(path);
    }

    /** What was called of the programs that change something. */
    String called() throws IOException {
        final Path calls = machine.resolve("called");
        return Files.exists(calls) ? Files.readString(calls) : "";
    }

    /** Runs a copy of the script whose fixed paths point into the folder, and returns its exit. */
    int run(final String... arguments) throws IOException, InterruptedException {
        final Path copy = machine.resolve("porelo-setup.sh");
        Files.writeString(
                copy,
                // 'kill' is the shell's own, so no program can stand in for it.
                "kill() { echo \"kill $*\" >>'"
                        + machine
                        + "/called'; }\n"
                        + Files.readString(ROOT.resolve("dist/dist-setup/target/porelo-setup.sh"))
                                .replace("/usr/share/keyrings/porelo.gpg", machine + "/porelo.gpg")
                                .replace(
                                        "/etc/apt/sources.list.d/porelo.list",
                                        machine + "/porelo.list")
                                .replace("/etc/apt/", machine + "/etc/apt/")
                                .replace("/etc/sub", machine + "/etc/sub")
                                .replace("/etc/passwd", machine + "/etc/passwd")
                                .replace(
                                        "PROCESS_FOLDERS=/proc",
                                        "PROCESS_FOLDERS=" + machine + "/processes")
                                .replace("/etc/group", machine + "/etc/group")
                                .replace("/run/systemd/system", machine + "/systemd")
                                .replace("/run/porelo-setup.", machine + "/lists.")
                                .replace("/var/tmp/", machine + "/var/tmp/")
                                .replace(
                                        "HOST_SETTINGS=/etc/porelo-host",
                                        "HOST_SETTINGS=" + machine + "/host")
                                .replace(
                                        "/usr/libexec/porelo-host/installation",
                                        machine + "/installation")
                                .replace(
                                        "PORELO_PROGRAM=/usr/bin/porelo",
                                        "PORELO_PROGRAM=" + machine + "/porelo")
                                .replace(
                                        "/usr/share/porelo/setup/porelo-gvisor.sh",
                                        machine + "/gvisor.sh")
                                .replace("/etc/yum.repos.d/porelo.repo", machine + "/porelo.repo")
                                .replace(
                                        "MOUNTS=/proc/self/mountinfo",
                                        "MOUNTS=" + machine + "/mounts")
                                .replace(
                                        "OWN_CGROUP=/proc/self/cgroup",
                                        "OWN_CGROUP=" + machine + "/cgroup")
                                .replace(
                                        "OWN_PLACE=/usr/share",
                                        "OWN_PLACE=" + machine + "/usr/share")
                                .replace(
                                        "RUNTIME_FOLDERS=/run/user",
                                        "RUNTIME_FOLDERS=" + machine + "/run-user")
                                .replace(
                                        "HOST_ACCOUNTS=/var/lib/porelo-host/accounts",
                                        "HOST_ACCOUNTS=" + machine + "/host-accounts")
                                .replace("/var/lib/systemd/linger", machine + "/linger")
                                .replace("/var/spool/porelo", machine + "/spool")
                                .replace(
                                        "RECORD_DIR=/var/lib/porelo",
                                        "RECORD_DIR=" + machine + "/record")
                                .replace("RECORD_TOP=/", "RECORD_TOP=" + machine)
                                .replace(
                                        "RECORD_OWNER=0",
                                        "RECORD_OWNER=" + Files.getAttribute(machine, "unix:uid")));
        final List<String> command = new ArrayList<>(List.of(shell, copy.toString()));
        command.addAll(List.of("--os-release", machine + "/etc/os-release"));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder = new ProcessBuilder(command);
        environment.give(builder, machine.resolve("bin"));
        final Path said = machine.resolve("out");
        final Path complained = machine.resolve("err");
        builder.redirectOutput(said.toFile()).redirectError(complained.toFile());
        final Process process = builder.start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        out = Files.readString(said);
        err = Files.readString(complained);
        environment.requireNothingRefused();
        return process.exitValue();
    }

    /** Runs the script under this shell: {@code sh} is another one on each system. */
    void shell(final String name) {
        shell = name;
    }

    void write(final String path, final String text) throws IOException {
        Files.createDirectories(machine.resolve(path).getParent());
        Files.writeString(machine.resolve(path), text);
    }

    /** Puts a program of this name first on the script's path. */
    void program(final String name, final String body) throws IOException {
        programAt("bin/" + name, body);
    }

    /** Puts a program at a path of the machine. */
    void programAt(final String path, final String body) throws IOException {
        Files.createDirectories(machine.resolve(path).getParent());
        // A path of its own: the script gives an account's half the machine's.
        write(path, "#!/bin/sh\nPATH='" + environment.path(machine.resolve("bin")) + "'\n" + body);
        mode(path, "rwx------");
    }

    /** Gives a path this mode, whatever the umask here. */
    void mode(final String path, final String mode) throws IOException {
        Files.setPosixFilePermissions(machine.resolve(path), PosixFilePermissions.fromString(mode));
    }

    /**
     * Makes the record's folder as the script does, so that a test is refused only for what it
     * changes.
     */
    void recordFolder() throws IOException {
        Files.createDirectory(machine.resolve("record"));
        mode("record", "rwxr-xr-x");
    }

    /** The record's file. */
    Path recordFile() {
        return machine.resolve("record/added.jsonl");
    }

    /** The record's lines. */
    List<String> record() throws IOException {
        return Files.readAllLines(recordFile());
    }

    /** The line of a package the script added. */
    static String packageLine(final String name) {
        return HEAD + "\"package\",\"name\":\"" + name + "\"}";
    }

    /** The line of a range the script gave an account. */
    static String subids(final String account, final String ids, final long from) {
        return HEAD
                + "\"subids\",\"account\":\""
                + account
                + "\",\"ids\":\""
                + ids
                + "\",\"from\":"
                + from
                + ",\"count\":65536}";
    }
}
