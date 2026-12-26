package org.fuin.porelo.acceptance;

import io.cucumber.java.en.Given;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.List;

/**
 * Makes a project whose image holds two small Maven builds that start containers, one with
 * Testcontainers and one with the docker-maven-plugin, and all they load, so a task without a
 * network builds them too, and docker compose. Its project file names the one image their
 * containers are made from.
 */
public final class ContainerBuildSteps {

    /** The image of the builds' containers. The builds name it by its tag alone. */
    static final String IMAGE =
            "postgres:16-alpine@sha256:e7642ac3e515e24afb33f63eb6a21f3326e4c0ae6110129f5ef206ee48502c93";

    private static final String FOLDER = "/opt/container-builds";

    private static final String MAVEN = "mvn -B -ntp -Dmaven.repo.local=" + FOLDER + "/m2";

    private static final String TESTS = "/src/test/java/org/example/";

    /** A file of the image, and the resource it is made from. */
    private record Placed(String path, String resource) {}

    private static final List<Placed> FILES =
            List.of(
                    new Placed("calls.sh", "calls.sh"),
                    new Placed("testcontainers/pom.xml", "testcontainers.xml"),
                    test("testcontainers", "TwoDatabasesTest.java"),
                    test("testcontainers", "Asks.java"),
                    test("testcontainers", "Copies.java"),
                    test("testcontainers", "LibrariesTest.java"),
                    new Placed("docker-maven-plugin/pom.xml", "docker-maven-plugin.xml"),
                    test("docker-maven-plugin", "DatabaseIT.java"),
                    test("docker-maven-plugin", "LibrariesTest.java"));

    private final TerminalSteps projects;

    /**
     * Creates the steps.
     *
     * @param projects Makes the project.
     */
    public ContainerBuildSteps(TerminalSteps projects) {
        this.projects = projects;
    }

    /**
     * Creates the project on the machine.
     *
     * @param name The project's name and directory.
     * @param securityClass Its class: {@code offline}, {@code guarded} or {@code online}.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a project called {string} of class {string} whose builds start containers")
    public void aProjectWhoseBuildsStartContainers(String name, String securityClass)
            throws IOException {
        if ("online".equals(securityClass)) {
            projects.anOnlineProjectSaying(name, projectFile());
        } else {
            projects.aProjectSaying(name, securityClass, projectFile());
        }
    }

    /**
     * Returns what the project file says beside its name, class and base image.
     *
     * @return The YAML, which goes on with the image's block.
     */
    static String projectFile() {
        final StringBuilder files = new StringBuilder("RUN true");
        for (final Placed each : FILES) {
            final String path = FOLDER + "/" + each.path();
            files.append(" && mkdir -p ")
                    .append(path, 0, path.lastIndexOf('/'))
                    .append(" && echo ")
                    .append(Base64.getEncoder().encodeToString(resource(each.resource())))
                    .append(" | base64 -d > ")
                    .append(path);
        }
        return """
          run: |
            RUN apt-get update && apt-get install -y --no-install-recommends \
        maven openjdk-21-jdk-headless docker-compose-v2 && rm -rf /var/lib/apt/lists/*
            %s
            RUN cd %s/testcontainers && %s test -Dtest=LibrariesTest \
        && cd ../docker-maven-plugin && %s verify -Ddocker.skip -Dit.test=LibrariesTest \
        && chmod -R a+rwX %s
        containers:
          images:
            - "%s"
        """
                .formatted(files, FOLDER, MAVEN, MAVEN, FOLDER, IMAGE);
    }

    private static Placed test(String build, String name) {
        return new Placed(build + TESTS + name, name);
    }

    private static byte[] resource(String name) {
        try (InputStream in =
                ContainerBuildSteps.class.getResourceAsStream("container-builds/" + name)) {
            if (in == null) {
                throw new IllegalStateException(
                        "no container-builds/" + name + " on the classpath");
            }
            return in.readAllBytes();
        } catch (IOException ex) {
            throw new IllegalStateException(name + " could not be read", ex);
        }
    }
}
