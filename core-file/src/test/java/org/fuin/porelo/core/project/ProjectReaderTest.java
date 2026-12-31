package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ProjectReader}. */
class ProjectReaderTest {

    private static final String MINIMAL =
            """
            project:
              name: "uc"
              description: "Ultimate Container"
              security_class: "online"
              upstream: "git@forge.example:example/uc.git"

            image:
              from: "ubuntu:24.04"
            """;

    private static Project read(String yaml) {
        return ProjectReader.read(new StringReader(yaml), "test.yml");
    }

    @Test
    void fileReadersKeepTheirOwnPlacement(@TempDir final Path dir) throws Exception {
        final Path file = Files.writeString(dir.resolve("project.yml"), MINIMAL);
        final ProjectReader plain = ProjectReader.plain();
        final ProjectReader placed =
                ProjectReader.placing(project -> project.toBuilder().name("placed").build());

        assertThat(placed.read(file).name()).isEqualTo("placed");
        assertThat(plain.read(file).name()).isEqualTo("uc");
        assertThat(placed.read(file).name()).isEqualTo("placed");
    }

    @Test
    void layeredReadersKeepTheirOwnPlacement(@TempDir final Path dir) throws Exception {
        final Path file = Files.writeString(dir.resolve("project.yml"), MINIMAL);
        final ProjectReader plain = ProjectReader.plain();
        final ProjectReader placed =
                ProjectReader.placing(project -> project.toBuilder().name("placed").build());

        try (var source = Files.newBufferedReader(file)) {
            assertThat(
                            placed.read(
                                            source,
                                            file.toString(),
                                            SnippetFiles.beside(file),
                                            java.util.List.of())
                                    .project()
                                    .name())
                    .isEqualTo("placed");
        }
        try (var source = Files.newBufferedReader(file)) {
            assertThat(
                            plain.read(
                                            source,
                                            file.toString(),
                                            SnippetFiles.beside(file),
                                            java.util.List.of())
                                    .project()
                                    .name())
                    .isEqualTo("uc");
        }
    }

    @Test
    void textReadsKeepTheDeclaredProjectWhenAPlacingReaderExists(@TempDir final Path dir)
            throws Exception {
        final Path file = Files.writeString(dir.resolve("project.yml"), MINIMAL);
        final ProjectReader placed =
                ProjectReader.placing(project -> project.toBuilder().name("placed").build());

        assertThat(placed.read(file).name()).isEqualTo("placed");
        assertThat(ProjectReader.read(new StringReader(MINIMAL), "project.yml").name())
                .isEqualTo("uc");
        assertThat(
                        ProjectReader.read(
                                        new StringReader(MINIMAL),
                                        "project.yml",
                                        SnippetFiles.beside(file))
                                .name())
                .isEqualTo("uc");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "Ws, lowercase",
        "w_s, lowercase",
        "abcdefghijklmnopq, 16",
        "porelo-x, porelo-"
    })
    void refusesAShortNameThatCannotBeEncoded(String shortName, String reason) {
        // A spelling outside the shared alphabet can alias another container's owner.
        assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL.replace(
                                                "name: \"uc\"",
                                                "name: \"uc\"\n  short: " + shortName)))
                .as("project.short must be validated before a task can use it")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("project.short")
                .hasMessageContaining(reason);
    }

    @Test
    void readsAnOptionalShortNameWithoutChangingTheProjectIdentity() throws Exception {
        final Project project = read(MINIMAL.replace("name: \"uc\"", "name: \"uc\"\n  short: ws"));
        assertThat(project.shortName())
                .as("the short spelling is available independently of the logical project")
                .isEqualTo("ws");
        assertThat(project.name()).as("the logical owner stays unchanged").isEqualTo("uc");
    }

    @Test
    void readsAProjectDefinition() {

        final Project project = read(MINIMAL);

        assertThat(project.name()).isEqualTo("uc");
        assertThat(project.description()).isEqualTo("Ultimate Container");
        assertThat(project.securityClass()).isEqualTo(SecurityClass.ONLINE);
        assertThat(project.baseImage()).isEqualTo("ubuntu:24.04");
        assertThat(project.imageName()).isEqualTo("porelo/uc");
        assertThat(project.upstream()).isEqualTo("git@forge.example:example/uc.git");
    }

    @Test
    void anOnlineProjectWithoutAnUpstreamIsRefused() {

        // Online puts the agent's own remote at the upstream, so without one the class means
        // nothing. Caught here rather than as a git error inside a container.
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                  security_class: "online"
                image:
                  from: "ubuntu:24.04"
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("is online, so it needs its central address");
    }

    @Test
    void theOtherClassesDoNotNeedAnUpstream() {

        // A guarded project keeps the gate in the path, and an approved push names the upstream on
        // the command line. Requiring it here would make the common case depend on the rare.
        assertThat(
                        read("""
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """)
                                .upstream())
                .isNull();
    }

    @Test
    void refusesSectionsItDoesNotKnowWithTheirLines() {

        // A section this Porelo does not know is no setting at all, so the file is refused rather
        // than read as if it applied.
        assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL
                                                + """
                mirror:
                  upstream_url: "https://example.com/x.git"
                """))
                .as("an unknown section is refused at its line")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(":" + (MINIMAL.lines().count() + 1) + ":")
                .hasMessageContaining("'mirror' is not a setting this Porelo knows");
    }

    // Harm: a file from a repository mounts a directory of whoever starts its task.
    @Test
    void noFileMountsADirectoryOfTheHost() {
        for (final String key : List.of("hostDirectory", "host_directory")) {
            assertThatThrownBy(() -> read(MINIMAL + key + ": \"/srv/shared\"\n"))
                    .as("the project's own %s", key)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("'" + key + "' is not a setting");
            assertThatThrownBy(
                            () ->
                                    read(
                                            MINIMAL
                                                    + "repositories:\n  one:\n    "
                                                    + key
                                                    + ": \"/srv/shared\"\n"))
                    .as("a repository's %s", key)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining(key)
                    .hasMessageContaining("is not a setting");
        }
    }

    @Test
    void descriptionIsOptional() {

        final Project project =
                read(
                        """
                project:
                  name: "uc"
                  security_class: "offline"
                image:
                  from: "ubuntu:24.04"
                """);

        assertThat(project.description()).isEmpty();
    }

    @Test
    void rejectsAMissingSection() {

        assertThatThrownBy(() -> read("project:\n  name: uc\n  security_class: offline\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'image' is required");
    }

    @Test
    void rejectsAMissingKey() {

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                image:
                  from: "ubuntu:24.04"
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("project.security_class");
    }

    @Test
    void rejectsAnUnknownSecurityClass() {

        assertThatThrownBy(() -> read(MINIMAL.replace("online", "yolo")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("offline, guarded, online");
    }

    @Test
    void rejectsANameThatWillNotSurviveTheLayersBelow() {

        assertThatThrownBy(() -> read(MINIMAL.replace("\"uc\"", "\"Ultimate Container\"")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("Invalid project name");
    }

    @Test
    void rejectsDuplicateKeys() {

        // A duplicate silently wins in most YAML readers. In a security policy that is a bug.
        assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL.replace(
                                                "image:\n  from", "image:\n  from: \"a\"\n  from")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'image.from' is written twice");
    }

    @Test
    void reportsTheOriginOfTheProblem() {

        assertThatThrownBy(
                        () -> ProjectReader.read(new StringReader("[]"), "/etc/porelo/project.yml"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("/etc/porelo/project.yml");
    }

    @Test
    void readsDeclaredLimits() {
        final Project project =
                ProjectReader.read(
                        new java.io.StringReader(
                                """
                project:
                  name: "demo"
                  security_class: "guarded"
                limits:
                  memory: "2g"
                  cpus: "1.5"
                  pids: 512
                image:
                  from: "ubuntu:24.04"
                """),
                        "test");

        assertThat(project.limits().memory()).isEqualTo("2g");
        assertThat(project.limits().cpus()).isEqualTo("1.5");
        assertThat(project.limits().pids()).isEqualTo(512);
    }

    @Test
    void readsTheLargestFileATaskTakesAsASize() {
        final Project project =
                ProjectReader.read(
                        new java.io.StringReader(
                                """
                project:
                  name: "demo"
                  security_class: "guarded"
                limits:
                  hand_in: "1g"
                image:
                  from: "ubuntu:24.04"
                """),
                        "test");

        assertThat(project.limits().handIn()).isEqualTo(1024L * 1024 * 1024);
        assertThat(project.limits().memory())
                .as("the other keys keep their defaults")
                .isEqualTo("8g");
    }

    @Test
    void theLargestFileTakenOutIsItsOwnSettingApartFromTheOneHandedIn() {
        final Project taken = read(MINIMAL + "\nlimits:\n  take_out: 1g\n");
        final Project handed = read(MINIMAL + "\nlimits:\n  hand_in: 1g\n");

        assertThat(taken.limits().takeOut()).isEqualTo(1024L * 1024 * 1024);
        assertThat(taken.limits().handIn()).isEqualTo(Limits.DEFAULT_HAND_IN);
        assertThat(handed.limits().takeOut()).isEqualTo(Limits.DEFAULT_TAKE_OUT);
        assertThat(read(MINIMAL).limits().takeOut()).isEqualTo(Limits.DEFAULT_TAKE_OUT);
    }

    @Test
    void refusesAHandInLimitThatIsNoSize() {
        assertThatThrownBy(
                        () ->
                                ProjectReader.read(
                                        new java.io.StringReader(
                                                """
                project:
                  name: "demo"
                  security_class: "guarded"
                limits:
                  hand_in: "lots"
                image:
                  from: "ubuntu:24.04"
                """),
                                        "test"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("limits.hand_in")
                .hasMessageContaining("lots");
    }

    @Test
    void keepsTheDefaultCpuLimitWhenOnlyOtherLimitsAreDeclared() {
        final Project project = read(MINIMAL + "\nlimits:\n  memory: 2g\n");
        assertThat(project.limits().cpus())
                .as("declaring memory alone must not remove the CPU bound")
                .isEqualTo("4");
    }

    @Test
    void fallsBackToTheDefaultLimits() {

        // The case that matters: a project file written before limits existed must still be
        // limited, not silently unlimited.
        final Project project =
                ProjectReader.read(
                        new java.io.StringReader(
                                """
                project:
                  name: "demo"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """),
                        "test");

        assertThat(project.limits()).isEqualTo(Limits.defaults());
    }

    @Test
    void readsWhereAptShouldFetchFrom() {

        final Project project =
                read(
                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                build:
                  package_sources:
                    - "http://mirror.corp.example/ubuntu/"
                    - "http://archive.ubuntu.com/ubuntu/"
                """);

        assertThat(project.declaresPackageSources()).isTrue();
        assertThat(project.effectivePackageSources())
                .containsExactly(
                        "http://mirror.corp.example/ubuntu/", "http://archive.ubuntu.com/ubuntu/");
    }

    @Test
    void readsTheImagesFromRunAndEnv() {

        // What a task's image is built from, as root: read wrongly, the image is not the one asked
        // for and nothing says so.
        final Project project =
                read(
                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "debian:13"
                  env:
                    JAVA_HOME: "/opt/java"
                    TOOL_HOME: "/opt/tool"
                  run: |
                    RUN apt-get install -y make
                """);

        assertThat(project.baseImage()).as("from").isEqualTo("debian:13");
        assertThat(project.imageSnippet()).as("run").isEqualTo("RUN apt-get install -y make\n");
        assertThat(project.imageEnv())
                .as("env, in the order written")
                .containsExactly(
                        java.util.Map.entry("JAVA_HOME", "/opt/java"),
                        java.util.Map.entry("TOOL_HOME", "/opt/tool"));
        assertThat(ImageSource.of(project).env())
                .as("the project's variables are a source of the task's image")
                .isEqualTo(project.imageEnv());
    }

    @Test
    void namingNoSourcesIsNotTheSameAsNamingTheDefault() {

        // The distinction is load-bearing: a base image with no apt is refused for a project that
        // asked for sources and left alone for one that asked for nothing.
        final Project project = read(MINIMAL);

        assertThat(project.declaresPackageSources()).isFalse();
        assertThat(project.effectivePackageSources())
                .isEqualTo(Project.DEFAULT_PACKAGE_SOURCES)
                .allMatch(
                        source -> source.startsWith("http://"),
                        "Ubuntu's mirrors serve no TLS; an https default never answers");
    }

    @Test
    void refusesSourcesThatCannotBeFetchedFrom() {

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                build:
                  package_sources: ["ftp://mirror.corp.example/ubuntu/"]
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("is not an http or https URL");

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                build:
                  package_sources: []
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("Remove the key to use the default");
    }

    @Test
    void readsWhatTheProjectMayReach() {

        final Project project =
                read(
                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                egress:
                  sets: [maven, nodejs]
                  domains: ["nexus.corp.example"]
                image:
                  from: "ubuntu:24.04"
                """);

        assertThat(project.egress().sets()).containsExactly("maven", "nodejs");
        assertThat(project.egress().domains()).containsExactly("nexus.corp.example");
    }

    @Test
    void aProjectThatDeclaresNothingReachesNothing() {

        // Absence is deny, not the generous default. A project file that says nothing about egress
        // must not acquire reachability because a later release added a set.
        assertThat(read(MINIMAL).egress().isEmpty()).isTrue();
    }

    @Test
    void anOfflineProjectCannotDeclareEgress() {

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                  security_class: "offline"
                egress:
                  sets: [maven]
                image:
                  from: "ubuntu:24.04"
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("offline")
                .hasMessageContaining("no egress");
    }

    @Test
    void refusesADomainThatWouldWriteResolverConfiguration() {

        // The domains become one argument, a list, of the task's resolver and proxy. A value
        // carrying a separator is not a bad host name - it is another name, written by whoever can
        // edit this file.
        final String[] hostile = {
            "evil.example\\nserver=/#/8.8.8.8",
            "evil.example/../..",
            "*.example.com",
            "http://evil.example",
            "evil example",
            "UPPER.example.com"
        };

        for (final String domain : hostile) {
            assertThatThrownBy(
                            () ->
                                    read(
                                            """
                    project:
                      name: "uc"
                      security_class: "guarded"
                    egress:
                      domains: ["%s"]
                    image:
                      from: "ubuntu:24.04"
                    """
                                                    .formatted(domain)))
                    .as("domain %s", domain)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("in 'egress.domains', expected a host name");
        }
    }

    @Test
    void refusesASetNameThatIsNotOne() {

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                egress:
                  sets: ["../../etc/passwd"]
                image:
                  from: "ubuntu:24.04"
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("Invalid egress set name");
    }

    @Test
    void refusesAScalarWhereAListWasMeant() {

        // 'sets: maven' is a plausible typo for 'sets: [maven]', and silently accepting it would
        // make the file's meaning depend on YAML rather than on what it says.
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                project:
                  name: "uc"
                  security_class: "guarded"
                egress:
                  sets: maven
                image:
                  from: "ubuntu:24.04"
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("must be a list");
    }

    @Test
    void letsAProjectOptOutOfTheMemoryCapOnPurpose() {
        final Project project =
                ProjectReader.read(
                        new java.io.StringReader(
                                """
                project:
                  name: "demo"
                  security_class: "guarded"
                limits:
                  memory: "none"
                image:
                  from: "ubuntu:24.04"
                """),
                        "test");

        assertThat(project.limits().memory()).isNull();
        assertThat(project.limits().pids()).isEqualTo(2048);
    }

    @Test
    void readsTheCredentialsEveryTaskOfTheProjectHolds() {
        final Project project =
                read(
                        MINIMAL
                                + """
                credentials:
                  search: brave-search
                  forge-app: forge
                """);

        assertThat(project.credentials())
                .containsExactly(
                        java.util.Map.entry("search", "brave-search"),
                        java.util.Map.entry("forge-app", "forge"));
        assertThat(read(MINIMAL).credentials()).isEmpty();
    }

    @Test
    void anOfflineProjectNamesNoUpstream() {
        // The host cloned an offline project's mirror from it on the first start: offline then
        // meant "offline after the first start". It never connects; a repository comes in as a
        // file.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL.replace(
                                                "security_class: \"online\"",
                                                "security_class: \"offline\"")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("is offline, so it names no central address")
                .hasMessageContaining("porelo gate restore");
    }

    @Test
    void anOfflineProjectsFurtherRepositoryNamesNoUpstream() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL.replace(
                                                                "security_class: \"online\"",
                                                                "security_class: \"offline\"")
                                                        .replace(
                                                                "  upstream: \"git@forge.example:example/uc.git\"\n",
                                                                "")
                                                + """
                repositories:
                  backend:
                    upstream: "git@forge.example:example/backend.git"
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("backend")
                .hasMessageContaining("names no central address");
    }

    @Test
    void anOfflineProjectWithoutAnUpstreamIsRead() {
        assertThat(
                        read(MINIMAL.replace(
                                                "security_class: \"online\"",
                                                "security_class: \"offline\"")
                                        .replace(
                                                "  upstream: \"git@forge.example:example/uc.git\"\n",
                                                ""))
                                .upstream())
                .isNull();
    }

    @Test
    void anOfflineProjectDeclaresNoCredentials() {
        // The broker would reach the destination for the task, and an offline project reaches
        // nothing.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL.replace(
                                                                "security_class: \"online\"",
                                                                "security_class: \"offline\"")
                                                        .replace(
                                                                "  upstream: \"git@forge.example:example/uc.git\"\n",
                                                                "")
                                                + """
                credentials:
                  search: brave-search
                """))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("can declare no 'credentials'");
    }

    @Test
    void anUpstreamOrImageThatGitOrPodmanWouldTakeForAnOptionIsRefused() {

        // An upstream reached 'git fetch' as it was written: '--upload-pack=<command>' ran that
        // command on the host at the next task start, and 'ext::' does the same by design.
        for (final String upstream :
                java.util.List.of(
                        "--upload-pack=touch /tmp/owned;false",
                        "ext::sh -c id",
                        "fd::3",
                        "git@host:repo\n--upload-pack=x")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    read(
                                            MINIMAL.replace(
                                                    "git@forge.example:example/uc.git",
                                                    upstream.replace("\n", "\\n"))))
                    .as(upstream)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("central");
        }
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> read(MINIMAL.replace("ubuntu:24.04", "--privileged")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("image.from");
    }

    @Test
    void aRepositorysUpstreamIsHeldToTheSameRule() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new Repository("work", "--upload-pack=x"))
                .isInstanceOf(ProjectException.class);
        assertThat(new Repository("work", "https://forge.example/o/r.git").upstream())
                .isEqualTo("https://forge.example/o/r.git");
        assertThat(new Repository("work", "/srv/git/r.git").upstream()).isEqualTo("/srv/git/r.git");
    }

    @Test
    void aSnippetFileIsReadFromTheRepositoryAndNowhereElse(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // Resolved as written, an absolute path, '../' or a link read any file the person can - a
        // key included - into the image the agent runs in, or into an error on their screen.
        final java.nio.file.Path repository =
                java.nio.file.Files.createDirectories(dir.resolve("repository"));
        java.nio.file.Files.writeString(dir.resolve("outside.txt"), "RUN echo secret");
        java.nio.file.Files.writeString(repository.resolve("snippet.txt"), "RUN echo inside");
        java.nio.file.Files.createSymbolicLink(
                repository.resolve("link.txt"), dir.resolve("outside.txt"));
        final java.nio.file.Path file = repository.resolve("project.yml");
        for (final String named :
                java.util.List.of(
                        "../outside.txt", dir.resolve("outside.txt").toString(), "link.txt")) {
            java.nio.file.Files.writeString(
                    file,
                    MINIMAL.replace(
                            "from: \"ubuntu:24.04\"",
                            "from: \"ubuntu:24.04\"\n  run_file: \"" + named + "\""));
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> ProjectReader.plain().read(file))
                    .as(named)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("run_file");
        }
        java.nio.file.Files.writeString(
                file,
                MINIMAL.replace(
                        "from: \"ubuntu:24.04\"",
                        "from: \"ubuntu:24.04\"\n  run_file: \"snippet.txt\""));
        assertThat(ProjectReader.plain().read(file).imageSnippet()).isEqualTo("RUN echo inside");
    }

    private static Project reviewed(final String project, final String repository) {
        return ProjectReader.read(
                new java.io.StringReader(
                        """
                        project:
                          name: "demo"
                          security_class: "online"
                          upstream: "git@forge.example:demo/demo.git"
                        %s
                        image:
                          from: "ubuntu:24.04"
                        repositories:
                          first:
                            upstream: "git@forge.example:demo/first.git"
                        %s
                        """
                                .formatted(project, repository)),
                "project.yml");
    }

    @Test
    void aFileThatSaysNothingMakesReviewOptionalAndNamesNoCentralSource() {
        final Project read = reviewed("", "");

        assertThat(read.review())
                .as("a person may merge without a second account")
                .isEqualTo("optional");
        assertThat(read.repositories().getFirst().review())
                .as("repositories inherit the optional default")
                .isEqualTo("optional");
        assertThat(read.repositories().getFirst().central())
                .as("its old name 'upstream' names no central, so a host places it as before")
                .isNull();
    }

    // Harm: a programmatically built project must not require a second account either.
    @Test
    void aProjectConstructedWithoutReviewAlsoMakesItOptional() {
        final Project project =
                Project.builder()
                        .name("demo")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        assertThat(project.review())
                .as("the model and file have the same default")
                .isEqualTo("optional");
    }

    @Test
    void aRepositoryConstructedWithoutReviewAlsoMakesItOptional() {
        final Repository repository = new Repository("first", null);
        assertThat(repository.review())
                .as("an omitted review needs no second account")
                .isEqualTo("optional");
    }

    @Test
    void aReviewAndACentralSourceAreRead() {
        final Project read =
                reviewed(
                        "  review: \"optional\"",
                        "    review: \"optional\"\n"
                                + "    central: \"git@forge.example:acme/first.git\"");

        assertThat(read.review()).isEqualTo("optional");
        assertThat(read.repositories().getFirst().review()).isEqualTo("optional");
        assertThat(read.repositories().getFirst().central())
                .isEqualTo("git@forge.example:acme/first.git");
    }

    @Test
    void aRepositoryWithoutItsOwnReviewTakesTheProjects() {
        // Harm: a merge refused for want of an approval the project said it needs not.
        assertThat(reviewed("  review: \"optional\"", "").repositories().getFirst().review())
                .as("an optional project makes a repository that says nothing optional")
                .isEqualTo("optional");
        assertThat(reviewed("  review: \"required\"", "").repositories().getFirst().review())
                .as("a required project keeps a repository that says nothing required")
                .isEqualTo("required");
    }

    @Test
    void aRepositoryNamingRequiredStaysRequiredUnderAnOptionalProject() {
        // Harm: a merge allowed without the approval its repository asks for.
        final Project read = reviewed("  review: \"optional\"", "    review: \"required\"");

        assertThat(read.review()).as("the project's own").isEqualTo("optional");
        assertThat(read.repositories().getFirst().review())
                .as("the repository's own review overrides the project's")
                .isEqualTo("required");
    }

    @Test
    void anyOtherReviewIsRefusedNamingTheKey() {
        assertThatThrownBy(() -> reviewed("  review: \"sometimes\"", ""))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("project.review");
        assertThatThrownBy(() -> reviewed("", "    review: \"sometimes\""))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("repositories.first.review");
    }

    @Test
    void aRowNamingCentralAloneSendsWorkThere() {
        final Project read =
                ProjectReader.read(
                        new java.io.StringReader(
                                """
                                project:
                                  name: "demo"
                                  security_class: "guarded"
                                image:
                                  from: "ubuntu:24.04"
                                repositories:
                                  first:
                                    central: "git@forge.example:acme/first.git"
                                """),
                        "test");

        assertThat(read.repositories().getFirst().central())
                .isEqualTo("git@forge.example:acme/first.git");
        assertThat(read.repositories().getFirst().upstream())
                .as("work goes to the one address the row names")
                .isEqualTo("git@forge.example:acme/first.git");
    }

    @Test
    void aRowNotYetRenamedKeepsWhereItsWorkWent() {
        final Project read = reviewed("", "    central: \"git@forge.example:acme/first.git\"");

        assertThat(read.repositories().getFirst().upstream())
                .as("the old 'upstream' is still where work goes")
                .isEqualTo("git@forge.example:demo/first.git");
        assertThat(read.repositories().getFirst().central())
                .isEqualTo("git@forge.example:acme/first.git");
    }

    private static final String WITH_TOOL_REPOSITORY =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            egress:
              domains: ["repo.example.org"]
            tool_repositories:
              - ecosystem: maven
                name: corp
                url: "https://repo.example.org/maven/"
            extensions:
              maven:
                mirrorOf:
                  corp: "*"
            """;

    @Test
    void readsTheToolsRepositoriesAndTheBlockKeptForTheirAdapter() {

        final Project project = read(WITH_TOOL_REPOSITORY);

        assertThat(project.toolRepositories())
                .as("each repository by its adapter, name and URL")
                .containsExactly(
                        new ToolRepository("maven", "corp", "https://repo.example.org/maven/"));
        assertThat(project.extensions())
                .as("the block is kept for its adapter as it is written")
                .containsExactly(
                        java.util.Map.entry(
                                "maven",
                                java.util.Map.of("mirrorOf", java.util.Map.of("corp", "*"))));
        assertThat(read(MINIMAL).toolRepositories())
                .as("a project that declares none has none")
                .isEmpty();
    }

    @Test
    void aRepositoryOnALiteralLoopbackAddressMayBePlainHttp() {

        final Project project =
                read(
                        WITH_TOOL_REPOSITORY.replace(
                                "https://repo.example.org/maven/", "http://127.0.0.1:8081/maven/"));

        assertThat(project.toolRepositories())
                .extracting(ToolRepository::url)
                .containsExactly("http://127.0.0.1:8081/maven/");
    }

    private static final String WITH_PRIVATE_REPOSITORY =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            tool_repositories:
              - ecosystem: maven
                name: corp
                url: "https://nexus.corp.example/repository/maven-releases/"
                credential: corp-nexus
            """;

    @Test
    void aRepositoryWithACredentialIsReadThroughTheBrokerAndNeedsNoEgressLine() {

        final Project project = read(WITH_PRIVATE_REPOSITORY);

        assertThat(project.toolRepositories())
                .as("its prefix and the credential that settles which one reads it")
                .containsExactly(
                        new ToolRepository(
                                "maven",
                                "corp",
                                "https://nexus.corp.example/repository/maven-releases/",
                                "corp-nexus"));
        assertThat(read(WITH_TOOL_REPOSITORY).toolRepositories().getFirst().credential())
                .as("an entry without one is as before")
                .isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("badPrivateRepositories")
    void refusesARepositoryWithACredentialTheBrokerCannotHoldToItsPrefix(
            final String why, final String yaml, final String said) {

        assertThatThrownBy(() -> read(yaml))
                .as(why)
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(said);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments>
            badPrivateRepositories() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        "plain http, even on loopback: the credential would go out in the clear",
                        WITH_PRIVATE_REPOSITORY.replace(
                                "https://nexus.corp.example", "http://127.0.0.1:8081"),
                        "'tool_repositories[1].url' of a repository with a credential must be"
                                + " https"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a query, which is no prefix",
                        WITH_PRIVATE_REPOSITORY.replace(
                                "maven-releases/\"", "maven-releases/?x=1\""),
                        "with no query and no fragment"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a fragment, which is no prefix",
                        WITH_PRIVATE_REPOSITORY.replace(
                                "maven-releases/\"", "maven-releases/#top\""),
                        "with no query and no fragment"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a credential that is no credential id",
                        WITH_PRIVATE_REPOSITORY.replace(
                                "credential: corp-nexus", "credential: \"Corp Nexus\""),
                        "'tool_repositories[1].credential' names no credential id"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a vault entry's name, which a credential id is not",
                        WITH_PRIVATE_REPOSITORY.replace(
                                "credential: corp-nexus", "credential: repository/corp-nexus"),
                        "'tool_repositories[1].credential' names no credential id"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a path that walks out of itself",
                        WITH_PRIVATE_REPOSITORY.replace(
                                "repository/maven-releases/", "repository/../admin/"),
                        "with no query and no fragment"));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("badToolRepositories")
    void refusesAToolRepositoryOrBlockATaskCannotTake(
            final String why, final String yaml, final String said) {

        assertThatThrownBy(() -> read(yaml))
                .as(why)
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(said);
    }

    @Test
    void aRefusedAddressWithUserInformationIsNeverRepeated() {

        // The refusal reaches logs and the room: the password in the address must not.
        assertThatThrownBy(
                        () ->
                                read(
                                        WITH_TOOL_REPOSITORY.replace(
                                                "https://repo.example.org",
                                                "https://alice:pw-4711@repo.example.org")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("without user information")
                .message()
                .doesNotContain("pw-4711")
                .doesNotContain("alice");
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments>
            badToolRepositories() {
        final String entry =
                """
                  - ecosystem: maven
                    name: corp
                    url: "https://repo.example.org/maven/"
                """;
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        "a dot would split the key that names it in a block",
                        WITH_TOOL_REPOSITORY.replace("name: corp", "name: corp.eu"),
                        "test.yml:10: 'tool_repositories[1].name'"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "two entries of one name",
                        WITH_TOOL_REPOSITORY.replace(
                                "extensions:",
                                entry.replace("ecosystem: maven", "ecosystem: npm")
                                        + "extensions:"),
                        "'corp' twice"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "plain http beyond loopback",
                        WITH_TOOL_REPOSITORY.replace("https://repo", "http://repo"),
                        "'tool_repositories[1].url' must be an https:// address"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a host the egress does not name, with the line to add",
                        WITH_TOOL_REPOSITORY.replace(
                                "domains: [\"repo.example.org\"]",
                                "domains: [\"other.example.org\"]"),
                        "add \"repo.example.org\" to 'egress.domains'"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a lookalike of the domain the egress names",
                        WITH_TOOL_REPOSITORY.replace(
                                "https://repo.example.org", "https://evilrepo.example.org"),
                        "add \"evilrepo.example.org\" to 'egress.domains'"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "user information in the address",
                        WITH_TOOL_REPOSITORY.replace(
                                "https://repo.example.org",
                                "https://alice:secret@repo.example.org"),
                        "without user information"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a host the egress refuses",
                        WITH_TOOL_REPOSITORY.replace(
                                "domains: [\"repo.example.org\"]",
                                "domains: [\"example.org\"]\n  refused: [\"repo.example.org\"]"),
                        "which 'egress.refused' names"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a block that is no mapping",
                        WITH_TOOL_REPOSITORY.replace(
                                "  maven:\n    mirrorOf:\n      corp: \"*\"\n",
                                "  maven: \"all\"\n"),
                        "'extensions.maven' must be a mapping"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a key in a block with no value",
                        WITH_TOOL_REPOSITORY.replace(
                                "  maven:\n    mirrorOf:\n      corp: \"*\"\n",
                                "  maven:\n    mirrorOf:\n"),
                        "'extensions.maven.mirrorOf' holds nothing"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a block deeper than the contract carries",
                        WITH_TOOL_REPOSITORY.replace(
                                "corp: \"*\"", "a: {b: {c: {d: {e: {f: {g: {h: x}}}}}}}"),
                        "deeper than 8 levels"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "a block larger than the contract carries",
                        WITH_TOOL_REPOSITORY.replace(
                                "corp: \"*\"", "corp: \"" + "x".repeat(17_000) + "\""),
                        "may have 16384"),
                org.junit.jupiter.params.provider.Arguments.of(
                        "an offline project declares none",
                        WITH_TOOL_REPOSITORY
                                .replace("guarded", "offline")
                                .replace("egress:\n  domains: [\"repo.example.org\"]\n", ""),
                        "is offline, so it declares no tool repositories"));
    }

    private static final String THREE_ADDRESSES =
            MINIMAL.replace("git@forge.example:example/uc.git", "UPSTREAM")
                    + """

                    repositories:
                      app:
                        upstream: "REPOSITORY"
                        central: "CENTRAL"
                    """;

    private static String addresses(final String own, final String each, final String central) {
        return THREE_ADDRESSES
                .replace("UPSTREAM", own)
                .replace("REPOSITORY", each)
                .replace("CENTRAL", central);
    }

    /** A file on this machine, read alone and with the files of a repository added. */
    private static java.util.List<Project> bothWays(final Path file) throws Exception {
        try (var source = Files.newBufferedReader(file)) {
            return java.util.List.of(
                    ProjectReader.plain().read(file),
                    ProjectReader.plain()
                            .read(
                                    source,
                                    file.toString(),
                                    SnippetFiles.beside(file),
                                    java.util.List.of())
                            .project());
        }
    }

    // Harm: a password in a project file's address goes into the mirror's settings and a task.
    @Test
    void aFilesAddressesAreUsedWithoutTheirCredentials(@TempDir final Path dir) throws Exception {
        final String text =
                addresses(
                        "https://me:marker-secret@forge.example/uc.git",
                        "ssh://git:marker-secret@forge.example/app.git",
                        "https://marker-secret@central.example/app.git");
        final Path file = Files.writeString(dir.resolve("project.yml"), text);

        for (final Project project : bothWays(file)) {
            assertThat(project.upstream()).isEqualTo("https://forge.example/uc.git");
            final Repository app = project.repositories().getFirst();
            assertThat(app.upstream()).isEqualTo("ssh://git@forge.example/app.git");
            assertThat(app.central()).isEqualTo("https://central.example/app.git");
            assertThat(project.toString()).doesNotContain("marker-secret");
        }
        assertThat(read(text).upstream())
                .as("a signed text is judged as it was written")
                .contains("marker-secret");
    }

    // Harm: nobody can tell which file and repository to correct, or the refusal prints it.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "https://me:pa/marker-secret@h.example/x, git@f.example:a, git@f.example:a, project.central",
        "git@f.example:a, hg::https://me:marker-secret@h.example/x, git@f.example:a, repositories.app.central",
        "git@f.example:a, git@f.example:a, me:marker-secret@h.example, repositories.app.central"
    })
    void anAddressWhosePasswordCannotBeToldApartIsRefusedAtItsKey(
            final String own,
            final String each,
            final String central,
            final String key,
            @TempDir final Path dir)
            throws Exception {
        final Path file =
                Files.writeString(dir.resolve("project.yml"), addresses(own, each, central));

        assertThatThrownBy(() -> ProjectReader.plain().read(file))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(file.toString())
                .hasMessageContaining("'" + key + "'")
                .hasMessageNotContainingAny("marker-secret", "h.example");
    }

    // Harm: a slip in the address makes the refusal print the password beside it.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "https://me:marker-secret@h.example/x y",
                "https://me:pa/marker-secret@h.example/x y",
                "ext::https://me:marker-secret@h.example/x"
            })
    void anAddressRefusedAsAnOptionIsRepeatedOnlyWithoutACredential(final String address) {
        assertThatThrownBy(() -> read(addresses(address, "git@f.example:a", "git@f.example:a")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("would read as an option")
                .hasMessageNotContaining("marker-secret");
        assertThatThrownBy(() -> new Repository("app", address))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("would read as an option")
                .hasMessageNotContaining("marker-secret");
        assertThatThrownBy(() -> new Repository("app", "https://h.example/x y"))
                .hasMessageContaining("'https://h.example/x y'");
    }
}
