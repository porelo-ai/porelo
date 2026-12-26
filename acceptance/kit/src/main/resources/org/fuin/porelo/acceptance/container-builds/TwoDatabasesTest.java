package org.example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.sql.DriverManager;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class TwoDatabasesTest {

    @Test
    void eachAnswersForItself() throws Exception {
        try (var one = new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("one");
                var two = new PostgreSQLContainer("postgres:16-alpine").withDatabaseName("two")) {
            one.start();
            two.start();
            assertNotEquals(one.getMappedPort(5432), two.getMappedPort(5432));
            assertEquals("one", name(one));
            assertEquals("two", name(two));
            assertEquals(List.of("POSTGRES_PASSWORD=" + one.getPassword()), passwords(one));
            System.out.println("the inspect answered at once with the password");
            System.out.println("both databases answered at once");
        }
    }

    /** What an inspect of the database says of its password. */
    private static List<String> passwords(PostgreSQLContainer database) {
        var seen = database.getDockerClient().inspectContainerCmd(database.getContainerId()).exec();
        return Stream.of(seen.getConfig().getEnv())
                .filter(each -> each.startsWith("POSTGRES_PASSWORD="))
                .toList();
    }

    private static String name(PostgreSQLContainer database) throws Exception {
        try (var connection =
                        DriverManager.getConnection(
                                database.getJdbcUrl(),
                                database.getUsername(),
                                database.getPassword());
                var row = connection.createStatement().executeQuery("select current_database()")) {
            row.next();
            return row.getString(1);
        }
    }
}
