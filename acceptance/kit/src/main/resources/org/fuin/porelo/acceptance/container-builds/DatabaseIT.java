package org.example;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.DriverManager;
import org.junit.jupiter.api.Test;

class DatabaseIT {

    @Test
    void answersAtItsPort() throws Exception {
        final String url =
                "jdbc:postgresql://localhost:" + System.getProperty("database.port") + "/postgres";
        try (var connection = DriverManager.getConnection(url, "postgres", "example");
                var row = connection.createStatement().executeQuery("select 40 + 2")) {
            row.next();
            assertEquals(42, row.getInt(1));
            System.out.println("the database answered at its port");
        }
    }
}
