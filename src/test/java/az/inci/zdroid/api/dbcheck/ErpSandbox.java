package az.inci.zdroid.api.dbcheck;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Lets write scenarios run against the local test database and leaves it exactly as it was:
 * <ul>
 *   <li>{@link #backup()} takes a full COPY_ONLY backup first, {@link #restoreBackup()} puts it back at the end;</li>
 *   <li>{@link #snapshot()} / {@link #revert()} take and return to a database snapshot between runs, so
 *       the legacy service and the new API start from the identical state.</li>
 * </ul>
 * Refuses to touch anything but {@value #DATABASE} on a local server. Reverting and restoring
 * disconnect every other session on the database (ROLLBACK IMMEDIATE).
 */
final class ErpSandbox implements AutoCloseable {

    static final String DATABASE = "BMSB1_T";
    private static final String SNAPSHOT = DATABASE + "_ZDROID_PARITY";

    private final Connection master;
    private final List<String> log;
    private Path backupFile;
    private boolean snapshotTaken;

    ErpSandbox(String jdbcUrl, String user, String password, List<String> log) throws SQLException {
        this.log = log;
        if (!jdbcUrl.contains("databaseName=" + DATABASE + ";") && !jdbcUrl.endsWith("databaseName=" + DATABASE)) {
            throw new IllegalStateException("Write scenarios run only against " + DATABASE + ", not " + jdbcUrl);
        }
        String host = jdbcUrl.replaceFirst("^jdbc:sqlserver://", "").split("[;:\\\\]")[0].toLowerCase();
        if (!List.of("localhost", "127.0.0.1", "(local)", ".").contains(host)) {
            throw new IllegalStateException("Write scenarios run only against a local server, not " + host);
        }
        Properties p = new Properties();
        p.setProperty("user", user);
        p.setProperty("password", password);
        this.master = DriverManager.getConnection(jdbcUrl.replace("databaseName=" + DATABASE, "databaseName=master"), p);
        master.setAutoCommit(true);
        if (!DATABASE.equals(text("SELECT name FROM sys.databases WHERE name = '" + DATABASE + "'"))) {
            throw new IllegalStateException(DATABASE + " not found");
        }
        if (text("SELECT name FROM sys.databases WHERE source_database_id = DB_ID('" + DATABASE + "')") != null) {
            throw new IllegalStateException(DATABASE + " already has a database snapshot; remove it first");
        }
    }

    /** Full COPY_ONLY backup to the server's default backup folder; does not affect other backups. */
    void backup() throws SQLException {
        String dir = text("SELECT CAST(SERVERPROPERTY('InstanceDefaultBackupPath') AS NVARCHAR(400))");
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        backupFile = Path.of(dir, DATABASE + "-before-zdroid-parity-" + stamp + ".bak");
        exec("BACKUP DATABASE [" + DATABASE + "] TO DISK = N'" + backupFile + "' WITH COPY_ONLY, INIT");
        log.add("Backup taken: " + backupFile);
    }

    void snapshot() throws SQLException {
        List<String[]> files = new ArrayList<>();
        try (Statement s = master.createStatement();
             ResultSet rs = s.executeQuery("SELECT name, physical_name FROM sys.master_files WHERE database_id = DB_ID('"
                     + DATABASE + "') AND type = 0")) {
            while (rs.next()) {
                files.add(new String[] {rs.getString(1), rs.getString(2)});
            }
        }
        StringBuilder on = new StringBuilder();
        for (String[] f : files) {
            Path dir = Path.of(f[1]).getParent();
            on.append(on.isEmpty() ? "" : ", ").append("(NAME = N'").append(f[0]).append("', FILENAME = N'")
                    .append(dir.resolve(SNAPSHOT + "_" + f[0] + ".ss")).append("')");
        }
        exec("CREATE DATABASE [" + SNAPSHOT + "] ON " + on + " AS SNAPSHOT OF [" + DATABASE + "]");
        snapshotTaken = true;
    }

    /** Back to the snapshot: every change since it was taken is undone. */
    void revert() throws SQLException {
        exec("ALTER DATABASE [" + DATABASE + "] SET SINGLE_USER WITH ROLLBACK IMMEDIATE");
        try {
            exec("RESTORE DATABASE [" + DATABASE + "] FROM DATABASE_SNAPSHOT = N'" + SNAPSHOT + "'");
        } finally {
            exec("ALTER DATABASE [" + DATABASE + "] SET MULTI_USER");
        }
    }

    void dropSnapshot() throws SQLException {
        if (snapshotTaken) {
            exec("DROP DATABASE [" + SNAPSHOT + "]");
            snapshotTaken = false;
        }
    }

    /** Puts the database back exactly as it was before {@link #backup()}. */
    void restoreBackup() throws SQLException {
        dropSnapshot();
        exec("ALTER DATABASE [" + DATABASE + "] SET SINGLE_USER WITH ROLLBACK IMMEDIATE");
        try {
            exec("RESTORE DATABASE [" + DATABASE + "] FROM DISK = N'" + backupFile + "' WITH REPLACE");
        } finally {
            exec("ALTER DATABASE [" + DATABASE + "] SET MULTI_USER");
        }
        log.add("Database restored from " + backupFile + " (the file is kept)");
    }

    Path backupFile() {
        return backupFile;
    }

    private String text(String sql) throws SQLException {
        try (Statement s = master.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private void exec(String sql) throws SQLException {
        try (Statement s = master.createStatement()) {
            s.setQueryTimeout(600);
            s.execute(sql);
            while (s.getMoreResults() || s.getUpdateCount() != -1) {
                // drain
            }
        }
    }

    @Override
    public void close() throws SQLException {
        try {
            dropSnapshot();
        } finally {
            master.close();
        }
    }

    static boolean exists(Path p) {
        return p != null && Files.exists(p);
    }
}
