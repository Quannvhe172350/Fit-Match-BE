package com.fitmatch.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses a connection-local temporary table; never changes application tables. */
@EnabledIfEnvironmentVariable(named = "FITMATCH_SLOT_TEST_URL", matches = "jdbc:mariadb://127\\.0\\.0\\.1:.*")
class CancelledPtSlotMigrationTest {

    private static final Pattern V112_OCCUPYING_PT_MODIFY = Pattern.compile(
            "(?is)(modify\\s+column\\s+occupying_pt_id\\s+.*?\\bpersistent)\\s*;");

    @Test
    void migrationReleasesCancellationStatusesAndStillRejectsDuplicateBookings() throws Exception {
        try (var connection = openConnection();
             var sql = connection.createStatement()) {
            sql.execute("create temporary table training_sessions (id bigint primary key, "
                    + "pt_profile_id bigint, session_date date, pt_slot_start time, status varchar(30), "
                    + "unique index uk_session_pt_slot(pt_profile_id, session_date, pt_slot_start))");
            sql.execute("insert into training_sessions values (1, 11, '2026-12-01', '08:00', 'CANCELLED_BY_CUSTOMER')");
            assertThatThrownBy(() -> sql.execute("insert into training_sessions values "
                    + "(2, 11, '2026-12-01', '08:00', 'SCHEDULED')")).isInstanceOf(SQLException.class);

            var migration = readMigration("V97__release_cancelled_pt_slots.sql");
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

    @Test
    void v112ExemptsGroupClassSeatsFromPtSlotUniquenessWhileKeepingPersonalSlotConflict() throws Exception {
        String v97 = readMigration("V97__release_cancelled_pt_slots.sql");
        String v112 = readMigration("V112__group_classes.sql");
        Matcher matcher = V112_OCCUPYING_PT_MODIFY.matcher(v112);
        assertThat(matcher.find())
                .as("V112 must redefine training_sessions.occupying_pt_id")
                .isTrue();
        String modifyOccupyingPtClause = matcher.group(1);

        try (var connection = openConnection();
             var sql = connection.createStatement()) {
            sql.execute("create temporary table training_sessions (id bigint primary key, "
                    + "pt_profile_id bigint, session_date date, pt_slot_start time, status varchar(30), "
                    + "unique index uk_session_pt_slot(pt_profile_id, session_date, pt_slot_start))");
            sql.execute(v97);
            sql.execute("alter table training_sessions add column group_class_id bigint, " + modifyOccupyingPtClause);

            // Personal PT session reserves the slot (occupying_pt_id = 11).
            sql.execute("insert into training_sessions "
                    + "(id, pt_profile_id, session_date, pt_slot_start, status, group_class_id) "
                    + "values (1, 11, '2026-12-01', '08:00', 'SCHEDULED', null)");
            assertThatThrownBy(() -> sql.execute("insert into training_sessions "
                    + "(id, pt_profile_id, session_date, pt_slot_start, status, group_class_id) "
                    + "values (2, 11, '2026-12-01', '08:00', 'SCHEDULED', null)"))
                    .isInstanceOf(SQLException.class);

            // Multiple SCHEDULED group class seats on the same PT slot share NULL occupying_pt_id and succeed.
            sql.execute("insert into training_sessions "
                    + "(id, pt_profile_id, session_date, pt_slot_start, status, group_class_id) "
                    + "values (3, 11, '2026-12-01', '08:00', 'SCHEDULED', 501)");
            sql.execute("insert into training_sessions "
                    + "(id, pt_profile_id, session_date, pt_slot_start, status, group_class_id) "
                    + "values (4, 11, '2026-12-01', '08:00', 'SCHEDULED', 501)");
            sql.execute("insert into training_sessions "
                    + "(id, pt_profile_id, session_date, pt_slot_start, status, group_class_id) "
                    + "values (5, 22, '2026-12-02', '09:00', 'SCHEDULED', 502)");
            sql.execute("insert into training_sessions "
                    + "(id, pt_profile_id, session_date, pt_slot_start, status, group_class_id) "
                    + "values (6, 22, '2026-12-02', '09:00', 'SCHEDULED', 502)");

            try (var rows = sql.executeQuery(
                    "select count(*), sum(case when occupying_pt_id is null then 1 else 0 end) from training_sessions")) {
                rows.next();
                assertThat(rows.getInt(1)).isEqualTo(5);
                assertThat(rows.getInt(2)).isEqualTo(4);
            }
        }
    }

    private static Connection openConnection() throws SQLException {
        return DriverManager.getConnection(
                System.getenv("FITMATCH_SLOT_TEST_URL"),
                resolveUser(),
                resolvePassword());
    }

    private static String resolveUser() {
        String primary = System.getenv("FITMATCH_SLOT_TEST_USER");
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        String fallback = System.getenv("IT_DB_USER");
        return (fallback != null && !fallback.isBlank()) ? fallback : "root";
    }

    private static String resolvePassword() {
        String primary = System.getenv("FITMATCH_SLOT_TEST_PASSWORD");
        if (primary != null) {
            return primary;
        }
        String fallback = System.getenv("IT_DB_PASSWORD");
        return fallback != null ? fallback : "";
    }

    private static String readMigration(String fileName) throws IOException {
        try (var in = CancelledPtSlotMigrationTest.class.getResourceAsStream("/db/migration/" + fileName)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        Path fallback = Path.of("src/main/resources/db/migration", fileName);
        if (Files.exists(fallback)) {
            return Files.readString(fallback, StandardCharsets.UTF_8);
        }
        throw new IllegalStateException("Migration SQL not found on classpath or at " + fallback);
    }
}
