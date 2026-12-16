package cc.provid.mcp.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

/** Initializes the unified platform and action tables in the single SQLite state database. */
@Component
public class Database {
    private static final List<String> SCHEMA = List.of(
            """
            CREATE TABLE IF NOT EXISTS users (
              username TEXT PRIMARY KEY,
              password_hash TEXT NOT NULL,
              role TEXT NOT NULL,
              enabled INTEGER NOT NULL DEFAULT 1,
              version INTEGER NOT NULL DEFAULT 1,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS sessions (
              digest TEXT PRIMARY KEY,
              username TEXT NOT NULL,
              expires INTEGER NOT NULL,
              created_at TEXT NOT NULL
            )""",
            "CREATE INDEX IF NOT EXISTS sessions_user ON sessions(username)",
            """
            CREATE TABLE IF NOT EXISTS subjects (
              name TEXT PRIMARY KEY,
              description TEXT NOT NULL DEFAULT '',
              enabled INTEGER NOT NULL DEFAULT 1,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS subject_action_grants (
              subject TEXT NOT NULL,
              flow_id TEXT NOT NULL,
              can_preview INTEGER NOT NULL DEFAULT 0,
              can_execute INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(subject, flow_id)
            )""",
            """
            CREATE TABLE IF NOT EXISTS subject_import_grants (
              subject TEXT NOT NULL,
              template_id TEXT NOT NULL,
              can_preview INTEGER NOT NULL DEFAULT 0,
              can_commit INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(subject, template_id)
            )""",
            """
            CREATE TABLE IF NOT EXISTS api_keys (
              id TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              key_prefix TEXT NOT NULL,
              key_hash TEXT NOT NULL UNIQUE,
              subject TEXT NOT NULL,
              scopes TEXT NOT NULL,
              expires_at INTEGER,
              revoked INTEGER NOT NULL DEFAULT 0,
              created_at TEXT NOT NULL,
              last_used_at TEXT
            )""",
            "CREATE INDEX IF NOT EXISTS keys_subject ON api_keys(subject)",
            """
            CREATE TABLE IF NOT EXISTS oauth_grants (
              digest TEXT PRIMARY KEY, kind TEXT NOT NULL, family TEXT NOT NULL,
              key_id TEXT NOT NULL, scope TEXT NOT NULL, challenge TEXT NOT NULL,
              client TEXT NOT NULL, redirect TEXT NOT NULL, resource TEXT NOT NULL, expires BIGINT NOT NULL
            )""",
            "CREATE INDEX IF NOT EXISTS oauth_family ON oauth_grants(family)",
            """
            CREATE TABLE IF NOT EXISTS audit_logs (
              id TEXT PRIMARY KEY,
              stamp BIGINT NOT NULL,
              actor TEXT,
              actor_type TEXT,
              subject TEXT,
              category TEXT,
              action TEXT,
              target TEXT,
              outcome TEXT,
              detail_json TEXT,
              client TEXT,
              elapsed_ms INTEGER
            )""",
            "CREATE INDEX IF NOT EXISTS audit_logs_time ON audit_logs(stamp DESC, id DESC)",
            """
            CREATE TABLE IF NOT EXISTS query_receipts (
              trace_id TEXT PRIMARY KEY,
              subject TEXT NOT NULL,
              args_json TEXT NOT NULL,
              digest TEXT NOT NULL,
              expires BIGINT NOT NULL,
              created_at BIGINT NOT NULL
            )""",
            "CREATE INDEX IF NOT EXISTS receipts_expiry ON query_receipts(expires)",
            """
            CREATE TABLE IF NOT EXISTS execution_guard (
              execution_id TEXT PRIMARY KEY, flow_id TEXT NOT NULL,
              subject TEXT NOT NULL, key_id TEXT NOT NULL, operation_id TEXT NOT NULL,
              revision TEXT NOT NULL, input_hash TEXT NOT NULL, trace_id TEXT NOT NULL,
              UNIQUE(flow_id,subject,operation_id)
            )""",
            """
            CREATE TABLE IF NOT EXISTS effect_log (
              execution_id TEXT NOT NULL, node_id TEXT NOT NULL, state TEXT NOT NULL,
              PRIMARY KEY(execution_id,node_id)
            )""",
            "CREATE TABLE IF NOT EXISTS import_owners (job_id TEXT PRIMARY KEY, owner TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS import_claims (preview_id TEXT PRIMARY KEY, job_id TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS published_versions (flow_id TEXT PRIMARY KEY, revision TEXT NOT NULL, tool_name TEXT UNIQUE)",
            """
            CREATE TABLE IF NOT EXISTS connections (
              id TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              kind TEXT NOT NULL,
              endpoint TEXT NOT NULL,
              config_enc TEXT,
              status TEXT NOT NULL,
              description TEXT,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS flows (
              id TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              description TEXT,
              status TEXT NOT NULL,
              dsl_json TEXT NOT NULL,
              mcp_enabled INTEGER NOT NULL DEFAULT 0,
              tool_name TEXT,
              risk_tier TEXT NOT NULL DEFAULT 'guarded_write',
              dry_run_supported INTEGER NOT NULL DEFAULT 1,
              idempotency_key_expr TEXT,
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS executions (
              id TEXT PRIMARY KEY,
              flow_id TEXT NOT NULL,
              flow_name TEXT NOT NULL,
              trigger_source TEXT NOT NULL,
              status TEXT NOT NULL,
              dry_run INTEGER NOT NULL DEFAULT 0,
              idempotency_key TEXT,
              input_json TEXT,
              output_json TEXT,
              steps_json TEXT,
              pending_node_id TEXT,
              duration_ms INTEGER,
              error TEXT,
              created_at TEXT NOT NULL,
              finished_at TEXT
            )""",
            """
            CREATE TABLE IF NOT EXISTS approvals (
              id TEXT PRIMARY KEY,
              type TEXT NOT NULL DEFAULT 'WRITE_APPROVAL',
              execution_id TEXT NOT NULL,
              flow_id TEXT NOT NULL,
              flow_name TEXT NOT NULL,
              tool_name TEXT NOT NULL,
              client_source TEXT NOT NULL,
              requester TEXT NOT NULL,
              risk_tier TEXT NOT NULL,
              summary TEXT,
              target_system TEXT,
              dry_run_diff_json TEXT,
              status TEXT NOT NULL,
              created_at TEXT NOT NULL,
              resolved_at TEXT,
              resolved_by TEXT
            )""",
            """
            CREATE TABLE IF NOT EXISTS idempotency_keys (
              flow_id TEXT NOT NULL,
              idem_key TEXT NOT NULL,
              execution_id TEXT NOT NULL,
              state TEXT NOT NULL,
              result_json TEXT,
              created_at TEXT NOT NULL,
              PRIMARY KEY (flow_id, idem_key)
            )""",
            """
            CREATE TABLE IF NOT EXISTS import_templates (
              id TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              description TEXT,
              columns_json TEXT NOT NULL,
              created_at TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS import_jobs (
              id TEXT PRIMARY KEY,
              template_id TEXT NOT NULL,
              template_name TEXT NOT NULL,
              file_name TEXT NOT NULL,
              status TEXT NOT NULL,
              total_rows INTEGER NOT NULL DEFAULT 0,
              valid_rows INTEGER NOT NULL DEFAULT 0,
              error_rows INTEGER NOT NULL DEFAULT 0,
              errors_json TEXT,
              created_at TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS import_rows (
              id TEXT PRIMARY KEY,
              job_id TEXT NOT NULL,
              row_no INTEGER NOT NULL,
              row_json TEXT NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS async_waits (
              token_hash TEXT PRIMARY KEY,
              execution_id TEXT NOT NULL,
              flow_id TEXT NOT NULL,
              node_id TEXT NOT NULL,
              kind TEXT NOT NULL,
              status TEXT NOT NULL,
              expires BIGINT NOT NULL,
              created_at TEXT NOT NULL,
              completed_at TEXT
            )""",
            "CREATE INDEX IF NOT EXISTS async_waits_execution ON async_waits(execution_id)",
            "CREATE INDEX IF NOT EXISTS async_waits_status ON async_waits(status, expires)"
    );

    private final JdbcTemplate jdbc;

    public Database(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        configureSqlite();
        for (String ddl : SCHEMA) jdbc.execute(ddl);
        jdbc.execute("CREATE INDEX IF NOT EXISTS preview_lookup ON execution_guard(key_id,flow_id,input_hash,revision)");
        jdbc.execute("CREATE INDEX IF NOT EXISTS executions_recent ON executions(created_at,id)");
        // Single-instance state: never automatically resubmit an interrupted external effect.
        jdbc.update("UPDATE executions SET status='RECONCILE' WHERE status='RUNNING' AND id IN (SELECT execution_id FROM execution_guard)");
        jdbc.update("UPDATE approvals SET status='RECONCILE' WHERE status='PROCESSING'");
        jdbc.update("UPDATE async_waits SET status='FAILED', completed_at=? WHERE status='PROCESSING'", Instant.now().toString());
        jdbc.update("""
                UPDATE async_waits SET status='CANCELLED', completed_at=?
                WHERE status='PENDING' AND execution_id IN (SELECT id FROM executions WHERE status<>'WAITING_CALLBACK')
                """, Instant.now().toString());
        jdbc.update("UPDATE flows SET status='DRAFT' WHERE status='PUBLISHED' AND id NOT IN (SELECT flow_id FROM published_versions)");
    }

    private void configureSqlite() {
        try (var connection = jdbc.getDataSource().getConnection()) {
            if (connection.getMetaData().getURL().startsWith("jdbc:sqlite:")) {
                try (var statement = connection.createStatement()) {
                    statement.execute("PRAGMA journal_mode=WAL");
                    statement.execute("PRAGMA busy_timeout=10000");
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("State initialization failed", ex);
        }
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }
}
