package org.evomaster.client.java.controller.internal.db.sql.h2;

import org.evomaster.client.java.controller.internal.SutController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class H2SeedRestoreOrderTest {

    @Test
    void smartCleanDoesNotReplaySeedsWhenNoTableWasAccessed() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:restore_" + UUID.randomUUID(), "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE LOCATIONS(ID INT PRIMARY KEY)");
            SutController controller = new DatabaseFakeH2SutController(connection, "INSERT INTO LOCATIONS VALUES (1);");
            controller.registerOrExecuteInitSqlCommandsIfNeeded();
            controller.cleanAccessedTables();
            try (ResultSet result = statement.executeQuery("SELECT ID FROM LOCATIONS")) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoresSeedStatementsInScriptOrder(boolean resetAll) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:restore_" + UUID.randomUUID(), "sa", "")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE LOCATIONS(ID INT PRIMARY KEY)");
                statement.execute("CREATE TABLE DEPARTMENTS(ID INT PRIMARY KEY, LOCATION_ID INT REFERENCES LOCATIONS(ID))");
                statement.execute("CREATE TABLE EMPLOYEES(ID INT PRIMARY KEY, DEPARTMENT_ID INT REFERENCES DEPARTMENTS(ID), MANAGER_ID INT REFERENCES EMPLOYEES(ID))");
                statement.execute("CREATE TABLE USER_CREDENTIALS(ID INT PRIMARY KEY, EMPLOYEE_ID INT REFERENCES EMPLOYEES(ID))");
            }
            String seed = "INSERT INTO LOCATIONS VALUES (1);\n"
                    + "INSERT INTO DEPARTMENTS VALUES (2, 1);\n"
                    + "INSERT INTO EMPLOYEES VALUES (3, 2, NULL);\n"
                    + "INSERT INTO USER_CREDENTIALS VALUES (5, 3);\n"
                    + "INSERT INTO EMPLOYEES VALUES (4, 2, 3);\n";
            SutController controller = new DatabaseFakeH2SutController(connection, seed);
            controller.registerOrExecuteInitSqlCommandsIfNeeded();
            assertNotNull(controller.getSqlDatabaseSchema());
            List<String> tables = Arrays.asList("PUBLIC.USER_CREDENTIALS", "PUBLIC.EMPLOYEES", "PUBLIC.DEPARTMENTS", "PUBLIC.LOCATIONS");
            for (int round = 0; round < 5; round++) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("INSERT INTO EMPLOYEES VALUES (99, 2, 3)");
                }
                controller.resetDatabase(resetAll ? null : tables);
                try (Statement statement = connection.createStatement();
                     ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM EMPLOYEES")) {
                    assertTrue(result.next());
                    assertEquals(2, result.getInt(1));
                }
                try (Statement statement = connection.createStatement();
                     ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM USER_CREDENTIALS C JOIN EMPLOYEES E ON C.EMPLOYEE_ID=E.ID")) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                }
            }
        }
    }
}
