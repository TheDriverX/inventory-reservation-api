package dev.learning.inventory;

import static org.assertj.core.api.Assertions.*;

import java.sql.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
class MigrationIT {
  @Container static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @Test
  void upgradesExistingV1DataWithoutInventingHistory() throws Exception {
    Flyway.configure()
        .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
        .target("1")
        .load()
        .migrate();
    UUID product = UUID.randomUUID();
    try (Connection c =
            DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Statement sql = c.createStatement()) {
      sql.execute(
          "INSERT INTO products VALUES ('"
              + product
              + "','Synthetic legacy product',4,'2025-01-01Z','2025-01-01Z')");
      for (String status : new String[] {"PENDING", "CONFIRMED", "CANCELLED"}) {
        sql.execute(
            "INSERT INTO reservations VALUES ('"
                + UUID.randomUUID()
                + "','"
                + product
                + "',2,'"
                + status
                + "','"
                + status
                + "','2025-01-01Z','2025-01-01Z')");
      }
      Flyway.configure()
          .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
          .load()
          .migrate();
      try (ResultSet rows =
          sql.executeQuery(
              "SELECT count(*) FROM reservations WHERE expires_at=created_at+interval '15"
                  + " minutes'")) {
        rows.next();
        assertThat(rows.getInt(1)).isEqualTo(3);
      }
      try (ResultSet rows = sql.executeQuery("SELECT count(*) FROM reservation_events")) {
        rows.next();
        assertThat(rows.getInt(1)).isZero();
      }
      try (ResultSet rows = sql.executeQuery("SELECT available_stock FROM products")) {
        rows.next();
        assertThat(rows.getInt(1)).isEqualTo(4);
      }
    }
  }
}
