package org.example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.sql.DriverManager;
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
            System.out.println("both databases answered at once");
        }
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
