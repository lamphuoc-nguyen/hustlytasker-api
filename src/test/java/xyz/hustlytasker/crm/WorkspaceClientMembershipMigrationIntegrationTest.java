package xyz.hustlytasker.crm;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class WorkspaceClientMembershipMigrationIntegrationTest {
    @Container static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine");

    @Test void legacySchemaWithoutFlywayHistoryRunsTheProductionV2ThroughV98Chain() throws Exception {
        var admin = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        admin.execute("CREATE DATABASE membership_legacy");
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/membership_legacy");
        var db = new JdbcTemplate(new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword()));
        // Recreate the old production schema without Flyway's history table, then baseline it at V1.
        db.execute(new ClassPathResource("db/migration/V1__baseline.sql").getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='flyway_schema_history'", Integer.class));
        Flyway flyway = Flyway.configure().dataSource(url, postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").defaultSchema("public")
                .baselineOnMigrate(true).baselineVersion("1").target("98").load();
        flyway.migrate();
        assertEquals("98", flyway.info().current().getVersion().getVersion());
        assertEquals(94, db.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE type='SQL' AND success", Integer.class));
        db.execute(new ClassPathResource("db/migration/V98__workspace_client_membership.sql").getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM \"WorkspaceClientMembership\"", Integer.class));
        assertEquals(0, flyway.migrate().migrationsExecuted);
    }

    @Test void upgradeAndReplayPreserveOriginalsAndDoNotTreatCopiedContentOrCreationLineageAsMembership() throws Exception {
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").target("97").load().migrate();
        var db = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        db.execute("""
                INSERT INTO "Profile" (id, name, "updatedAt") VALUES ('p', 'Team', now()), ('other', 'Other', now());
                INSERT INTO "Workspace" (id, name, "profileId", "updatedAt") VALUES ('aug', 'August', 'p', now()), ('sep', 'September', 'p', now());
                INSERT INTO "Client" (id, name, "profileId", "workspaceId", "updatedAt") VALUES
                  (9801, 'Task project', 'p', NULL, now()), (9802, 'Folder project', 'p', NULL, now()),
                  (9803, 'Ambiguous empty', 'p', 'aug', now()), (9804, 'Foreign client', 'other', NULL, now());
                INSERT INTO "Task" (id, title, "workspaceId", "clientId", "updatedAt") VALUES
                  ('membership-task', 'Keep original', 'aug', 9801, '2026-08-01'), ('corrupt-foreign', 'Excluded', 'aug', 9804, '2026-08-01');
                INSERT INTO "ProjectFolder" (id, name, "workspaceId", "clientId", "updatedAt") VALUES ('folder', 'Keep folder', 'sep', 9802, now());
                INSERT INTO "ProjectWorkspaceBrief" ("clientId", "workspaceId", "profileId", content, "legacyClientId")
                  VALUES (9803, 'aug', 'p', 'V91 copied content', 9803);
                """);
        String taskBefore = db.queryForObject("SELECT row_to_json(t)::text FROM \"Task\" t WHERE id='membership-task'", String.class);
        String clientBefore = db.queryForObject("SELECT row_to_json(c)::text FROM \"Client\" c WHERE id=9803", String.class);
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").target("98").load().migrate();
        String sql = new ClassPathResource("db/migration/V98__workspace_client_membership.sql").getContentAsString(StandardCharsets.UTF_8);
        db.execute(sql); db.execute(sql);
        assertEquals(2, db.queryForObject("SELECT count(*) FROM \"WorkspaceClientMembership\"", Integer.class));
        assertEquals("LEGACY_TASK", db.queryForObject("SELECT origin FROM \"WorkspaceClientMembership\" WHERE \"workspaceId\"='aug' AND \"clientId\"=9801", String.class));
        assertEquals("LEGACY_FOLDER", db.queryForObject("SELECT origin FROM \"WorkspaceClientMembership\" WHERE \"workspaceId\"='sep' AND \"clientId\"=9802", String.class));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM \"WorkspaceClientMembership\" WHERE \"clientId\" IN (9803,9804)", Integer.class));
        assertEquals(taskBefore, db.queryForObject("SELECT row_to_json(t)::text FROM \"Task\" t WHERE id='membership-task'", String.class));
        assertEquals(clientBefore, db.queryForObject("SELECT row_to_json(c)::text FROM \"Client\" c WHERE id=9803", String.class));
    }
}
