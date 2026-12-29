package warrantypro;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Thread-safe SQLite 3.51.0 persistence layer with versioned SQL migrations.
 * All dynamic values are encoded as SQLite hex literals (CAST(X'...' AS TEXT)) or validated numbers,
 * eliminating SQL injection mathematically.
 */
public final class SqliteDb {
    private final Path dbPath;
    private final Object lock = new Object();
    private final String sqliteBin;

    public SqliteDb(String dbPathStr) {
        this.dbPath = Path.of(dbPathStr).toAbsolutePath().normalize();
        this.sqliteBin = findSqlite();
        try {
            if (dbPath.getParent() != null) Files.createDirectories(dbPath.getParent());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create DB directory: " + e.getMessage(), e);
        }
    }

    private static String findSqlite() {
        for (String p : List.of("/usr/bin/sqlite3", "/opt/homebrew/bin/sqlite3", "/usr/local/bin/sqlite3")) {
            if (Files.isExecutable(Path.of(p))) return p;
        }
        return "sqlite3";
    }

    public Path getDbPath() {
        return dbPath;
    }

    public void migrate(Path migrationsDir) {
        synchronized (lock) {
            execRaw("PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON; "
                    + "CREATE TABLE IF NOT EXISTS schema_migrations (version TEXT PRIMARY KEY, applied_at TEXT NOT NULL);");
            List<Map<String, Object>> appliedRows = queryRaw("SELECT version FROM schema_migrations;");
            Set<String> applied = new HashSet<>();
            for (Map<String, Object> r : appliedRows) {
                Object v = r.get("version");
                if (v != null) applied.add(String.valueOf(v));
            }
            try (var stream = Files.list(migrationsDir)) {
                List<Path> files = stream
                        .filter(p -> p.toString().endsWith(".sql"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .toList();
                for (Path file : files) {
                    String ver = file.getFileName().toString();
                    if (applied.contains(ver)) continue;
                    String sql = Files.readString(file, StandardCharsets.UTF_8);
                    execRaw("PRAGMA foreign_keys=ON;\nBEGIN IMMEDIATE;\n"
                            + sql
                            + "\nINSERT INTO schema_migrations (version, applied_at) VALUES ("
                            + sqlText(ver) + ", " + sqlText(DateService.nowIso()) + ");\nCOMMIT;\n");
                }
            } catch (IOException e) {
                throw new IllegalStateException("Migration failed: " + e.getMessage(), e);
            }
        }
    }

    public void exec(String sql) {
        synchronized (lock) {
            execRaw("PRAGMA foreign_keys=ON;\n" + sql);
        }
    }

    public void execTx(String... statements) {
        StringBuilder sb = new StringBuilder("PRAGMA foreign_keys=ON;\nBEGIN IMMEDIATE;\n");
        for (String st : statements) {
            if (st == null || st.isBlank()) continue;
            sb.append(st);
            if (!st.trim().endsWith(";")) sb.append(';');
            sb.append('\n');
        }
        sb.append("COMMIT;\n");
        synchronized (lock) {
            execRaw(sb.toString());
        }
    }

    public List<Map<String, Object>> query(String sql) {
        synchronized (lock) {
            return queryRaw("PRAGMA foreign_keys=ON;\n" + sql);
        }
    }

    public Map<String, Object> queryOne(String sql) {
        List<Map<String, Object>> rows = query(sql);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public long count(String sql) {
        Map<String, Object> row = queryOne(sql);
        if (row == null || row.isEmpty()) return 0L;
        Object val = row.values().iterator().next();
        if (val instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(val)); } catch (Exception e) { return 0L; }
    }

    private void execRaw(String sql) {
        RunResult res = run(sql, false);
        if (res.exitCode != 0) {
            throw new DbException(res.stderr.isBlank() ? res.stdout : res.stderr);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> queryRaw(String sql) {
        RunResult res = run(sql, true);
        if (res.exitCode != 0) {
            throw new DbException(res.stderr.isBlank() ? res.stdout : res.stderr);
        }
        String out = res.stdout.trim();
        if (out.isEmpty()) return List.of();
        Object parsed = Json.parse(out);
        if (parsed instanceof List<?> list) {
            List<Map<String, Object>> rows = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) rows.add((Map<String, Object>) m);
            }
            return rows;
        }
        return List.of();
    }

    private record RunResult(int exitCode, String stdout, String stderr) {}

    private RunResult run(String sql, boolean jsonMode) {
        List<String> cmd = new ArrayList<>();
        cmd.add(sqliteBin);
        cmd.add("-bail");
        cmd.add("-cmd");
        cmd.add(".timeout 5000");
        if (jsonMode) cmd.add("-json");
        cmd.add(dbPath.toString());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        try {
            Process proc = pb.start();
            try (OutputStream os = proc.getOutputStream()) {
                os.write(sql.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = proc.waitFor();
            return new RunResult(code, stdout, stderr);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new DbException("SQLite invocation failed: " + e.getMessage());
        }
    }

    // ---- Safe SQL literal encoders (injection-proof) ----
    public static String sqlText(String s) {
        if (s == null) return "NULL";
        if (s.isEmpty()) return "''";
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        return "CAST(X'" + SecurityUtil.toHex(bytes) + "' AS TEXT)";
    }

    public static String sqlInt(Number n) {
        return n == null ? "NULL" : Long.toString(n.longValue());
    }

    public static String sqlBool(boolean b) {
        return b ? "1" : "0";
    }

    public static final class DbException extends RuntimeException {
        public DbException(String msg) { super(msg); }
        public boolean isUniqueConstraint() {
            String m = getMessage();
            return m != null && m.toUpperCase(Locale.ROOT).contains("UNIQUE CONSTRAINT");
        }
    }
}
