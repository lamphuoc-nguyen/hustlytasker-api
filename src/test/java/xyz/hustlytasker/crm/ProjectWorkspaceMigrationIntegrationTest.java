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

/** Real V89 -> V91 conversion and repeat/restore against throwaway Postgres, without any application listeners. */
@Testcontainers
class ProjectWorkspaceMigrationIntegrationTest {
    @Container static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine");

    private JdbcTemplate db() {
        return new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }
    private Flyway migrations(String target) {
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").target(target).load();
    }
    private String sql(String name) throws Exception {
        return new ClassPathResource("db/migration/" + name).getContentAsString(StandardCharsets.UTF_8);
    }
    private int count(JdbcTemplate db, String table) { return db.queryForObject("SELECT count(*) FROM \"" + table + "\"", Integer.class); }
    private String original(JdbcTemplate db, String table, String id) {
        String projection = table.equals("ClientContact") ? "to_jsonb(t) - 'workspaceId' - 'legacyContactId' - 'convertedAt'" : "to_jsonb(t)";
        return db.queryForObject("SELECT (" + projection + ")::text FROM \"" + table + "\" t WHERE id = ?", String.class, id);
    }

    @Test
    void snapshotsEveryWorkspaceWithoutChangingOriginalsAudienceOrSubscriptionsAndRestoresWithoutOverwriting() throws Exception {
        migrations("89").migrate();
        JdbcTemplate db = db();
        db.execute("""
                INSERT INTO "Profile" (id, name, "updatedAt") VALUES ('source-profile', 'Source', now()), ('foreign-profile', 'Foreign', now());
                INSERT INTO "Workspace" (id, name, "profileId", "updatedAt") VALUES
                  ('one', 'One', 'source-profile', now()), ('two', 'Two', 'source-profile', now()), ('foreign', 'Foreign', 'foreign-profile', now());
                INSERT INTO "Client" (id, name, "profileId", "updatedAt", brief) VALUES (9101, 'Brand', 'source-profile', now(), '<p>Original brief</p>');
                INSERT INTO "ClientLink" (id, "clientId", "profileId", url, label) VALUES ('source-link', 9101, 'source-profile', 'https://example.com/reference', 'Reference');
                INSERT INTO "ClientContact" (id, "clientId", "profileId", name, email, "emailEnabled", "emailUnsubscribeToken", "emailUnsubscribedAt", "slackEnabled", "slackWebhookEncrypted")
                  VALUES ('source-contact', 9101, 'source-profile', 'Contact', 'migration@example.com', true, 'fixture-opt-out-token', NULL, true, 'fixture-ciphertext');
                INSERT INTO "ClientEmailOptOut" ("profileId", email) VALUES ('source-profile', 'migration@example.com');
                INSERT INTO "Task" (id, title, "workspaceId", "clientId", "updatedAt") VALUES ('source-task', 'Task', 'one', 9101, now());
                INSERT INTO "ClientInvite" (id, "workspaceId", "contactId", "taskId", "tokenHash", "tokenEncrypted")
                  VALUES ('existing-invite', 'one', 'source-contact', 'source-task', 'fixture-hash', 'fixture-ciphertext');
                """);
        String contactBefore = original(db, "ClientContact", "source-contact");
        String linkBefore = original(db, "ClientLink", "source-link");
        String inviteBefore = original(db, "ClientInvite", "existing-invite");
        String briefBefore = db.queryForObject("SELECT row_to_json(t)::text FROM \"Client\" t WHERE id = 9101", String.class);
        int notices = count(db, "Notification"), messages = count(db, "ClientMessageDelivery"), sessions = count(db, "GuestSession");

        migrations("91").migrate();
        assertEquals(2, count(db, "ProjectWorkspaceBrief"));
        assertEquals(2, count(db, "ProjectWorkspaceLink"));
        assertEquals(3, count(db, "ClientContact"));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM \"ProjectWorkspaceBrief\" WHERE \"workspaceId\" = 'foreign'", Integer.class));
        assertEquals(contactBefore, original(db, "ClientContact", "source-contact"));
        assertEquals(linkBefore, original(db, "ClientLink", "source-link"));
        assertEquals(inviteBefore, original(db, "ClientInvite", "existing-invite"));
        assertEquals(briefBefore, db.queryForObject("SELECT row_to_json(t)::text FROM \"Client\" t WHERE id = 9101", String.class));
        assertEquals(1, count(db, "ClientInvite"));
        assertEquals(notices, count(db, "Notification")); assertEquals(messages, count(db, "ClientMessageDelivery")); assertEquals(sessions, count(db, "GuestSession"));
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM "ClientContact" WHERE "legacyContactId" = 'source-contact'
                  AND NOT "emailEnabled" AND NOT "whatsappEnabled" AND NOT "slackEnabled"
                  AND "slackWebhookEncrypted" IS NULL AND "emailUnsubscribedAt" IS NOT NULL
                  AND "emailUnsubscribeToken" <> 'fixture-opt-out-token'
                """, Integer.class));
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM "ProjectContentInventory" a JOIN "ProjectContentInventory" b ON a."clientId" = b."clientId"
                WHERE a."runKey" = 'V91' AND a.phase = 'AFTER' AND b."runKey" = 'V91' AND b.phase = 'BEFORE'
                  AND a."briefHash" = b."briefHash" AND a."linksHash" = b."linksHash" AND a."contactsHash" = b."contactsHash"
                """, Integer.class));

        int inventory = count(db, "ProjectContentInventory");
        db.execute(sql("V90__project_workspace_brief.sql"));
        db.execute(sql("V91__project_workspace_content.sql"));
        assertEquals(2, count(db, "ProjectWorkspaceBrief")); assertEquals(2, count(db, "ProjectWorkspaceLink"));
        assertEquals(3, count(db, "ClientContact")); assertEquals(inventory, count(db, "ProjectContentInventory"));

        db.update("UPDATE \"ProjectWorkspaceBrief\" SET content = 'Written after conversion', revision = 2 WHERE \"workspaceId\" = 'one'");
        db.update("DELETE FROM \"ProjectWorkspaceLink\" WHERE \"workspaceId\" = 'one'");
        db.queryForList("SELECT * FROM project_content_restore('one', 9101, 'MISSING_ONLY', false)");
        assertEquals(1, count(db, "ProjectWorkspaceLink")); // dry run has no writes
        db.queryForList("SELECT * FROM project_content_restore('one', 9101, 'MISSING_ONLY', true)");
        assertEquals(2, count(db, "ProjectWorkspaceLink"));
        assertEquals("Written after conversion", db.queryForObject("SELECT content FROM \"ProjectWorkspaceBrief\" WHERE \"workspaceId\" = 'one'", String.class));
        assertEquals("<p>Original brief</p>", db.queryForObject("SELECT content FROM \"ProjectWorkspaceBrief\" WHERE \"workspaceId\" = 'two'", String.class));
        assertEquals(inviteBefore, original(db, "ClientInvite", "existing-invite"));
    }
}
