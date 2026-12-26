package org.example;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Copies files into a database and out of it. Its name keeps it out of a build that names no test.
 */
class Copies {

    @Test
    void goInBeforeTheStartAndWhileItRunsAndComeBack() throws Exception {
        try (var database =
                new PostgreSQLContainer("postgres:16-alpine")
                        .withCopyToContainer(
                                Transferable.of("create table copied as select 42 as answer;"),
                                "/docker-entrypoint-initdb.d/init.sql")) {
            database.start();
            try (var connection =
                            DriverManager.getConnection(
                                    database.getJdbcUrl(),
                                    database.getUsername(),
                                    database.getPassword());
                    var row =
                            connection
                                    .createStatement()
                                    .executeQuery("select answer from copied")) {
                row.next();
                assertEquals(42, row.getInt(1));
                System.out.println("the script copied before the start answered at once");
            }

            // The folder is the database's own user's, and Docker's root writes there too.
            final String path = "/var/lib/postgresql/data/late/note";
            database.copyFileToContainer(Transferable.of("marker", 0100640), path);
            assertEquals(
                    "0:0 640",
                    database.execInContainer("stat", "-c", "%u:%g %a", path).getStdout().trim());
            assertEquals(
                    "marker",
                    database.copyFileFromContainer(
                            path, in -> new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            System.out.println("the file copied while it runs answered at its path");
        }
    }
}
