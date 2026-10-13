package com.fitmatch.service;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Migrates an isolated random schema; does not read application configuration. */
@EnabledIfEnvironmentVariable(named="FITMATCH_SLOT_TEST_URL", matches="jdbc:mariadb://127\\.0\\.0\\.1:.*")
class PtAddonMigrationTest {
    @Test void allMigrationsKeepOriginalOrderAnchorAndAddAnExclusiveAddonTarget() throws Exception {
        String url = System.getenv("FITMATCH_SLOT_TEST_URL");
        String schema = "fitmatch_migration_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, "root", ""); var sql = connection.createStatement()) {
            sql.execute("create database " + schema + " character set utf8mb4 collate utf8mb4_unicode_ci");
            try {
                var result = Flyway.configure().dataSource(url, "root", "").schemas(schema).defaultSchema(schema)
                        .locations("filesystem:src/main/resources/db/migration").load().migrate();
                assertThat(result.migrationsExecuted).isGreaterThan(90);
                sql.execute("use " + schema);
                assertThatThrownBy(() -> sql.execute("insert into payment_orders (ref_code,amount,status,created_at) "
                        + "values ('FM1ABCDEF',100000,'PENDING',now())")).isInstanceOf(java.sql.SQLException.class);
                try (var rows = sql.executeQuery("show columns from session_pt_addons like 'active_session_id'")) {
                    assertThat(rows.next()).isTrue();
                }
            } finally { sql.execute("drop database " + schema); }
        }
    }
}
