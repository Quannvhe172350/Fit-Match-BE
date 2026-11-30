package com.fitmatch.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses a connection-local temporary table; never changes application tables. */
@EnabledIfEnvironmentVariable(named = "FITMATCH_SLOT_TEST_URL", matches = "jdbc:mariadb://127\\.0\\.0\\.1:.*")
class CancelledPtSlotMigrationTest {
    @Test
    void migrationReleasesCancellationStatusesAndStillRejectsDuplicateBookings() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("FITMATCH_SLOT_TEST_URL"), "root", "");
             var sql = connection.createStatement()) {
            sql.execute("create temporary table training_sessions (id bigint primary key, "
                    + "pt_profile_id bigint, session_date date, pt_slot_start time, status varchar(30), "
                    + "unique index uk_session_pt_slot(pt_profile_id, session_date, pt_slot_start))");
            sql.execute("insert into training_sessions values (1, 11, '2026-12-01', '08:00', 'CANCELLED_BY_CUSTOMER')");
            assertThatThrownBy(() -> sql.execute("insert into training_sessions values "
                    + "(2, 11, '2026-12-01', '08:00', 'SCHEDULED')")).isInstanceOf(SQLException.class);

            var migration = Files.readString(Path.of("src/main/resources/db/migration/V97__release_cancelled_pt_slots.sql"));
            sql.execute(migration);
            sql.execute("insert into training_sessions values (2, 11, '2026-12-01', '08:00', 'SCHEDULED', default)");
            assertThatThrownBy(() -> sql.execute("insert into training_sessions values "
                    + "(3, 11, '2026-12-01', '08:00', 'SCHEDULED', default)")).isInstanceOf(SQLException.class);
            sql.execute("update training_sessions set status = 'CANCELLED' where id = 2");
            sql.execute("insert into training_sessions values (3, 11, '2026-12-01', '08:00', 'SCHEDULED', default)");
            sql.execute("insert into training_sessions values (4, 11, '2026-12-01', '08:00', 'CANCELLED_BY_GYM', default)");
            sql.execute("insert into training_sessions values (5, null, '2026-12-01', null, 'SCHEDULED', default)");
            sql.execute("insert into training_sessions values (6, null, '2026-12-01', null, 'SCHEDULED', default)");
            try (var rows = sql.executeQuery("select count(*) from training_sessions")) {
                rows.next();
                assertThat(rows.getInt(1)).isEqualTo(6);
            }
        }
    }
}
