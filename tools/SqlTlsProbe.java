import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Security;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Finds which old TLS settings an ERP SQL Server needs. Run by sql-tls-probe.ps1, once per level, each in
 * its own JVM (the JDK reads the setting once). Reads ZDROID_DB_URL, _USER and _PASSWORD from the .env
 * file given; prints the server's version on success, the error otherwise. Changes nothing.
 *
 *   level 0: Java's defaults
 *   level 1: only RSA + SHA-1 handshake signatures (ZDROID_DB_LEGACY_TLS=sha1)
 *   level 2: + TLS 1.0 / 1.1 and TLS_RSA cipher suites (=true)
 *   level 3: + 3DES cipher suites (=3des)
 *   level 4: + RC4 cipher suites (=rc4)
 *   level 5: nothing disabled at all, SSLv3 too (=all)
 */
public class SqlTlsProbe {

    static final List<List<String>> LEVELS = List.of(
            List.of(),
            List.of("rsa_pkcs1_sha1 usage HandshakeSignature"),
            List.of("TLSv1", "TLSv1.1", "TLS_RSA_*"),
            List.of("TLSv1", "TLSv1.1", "TLS_RSA_*", "3DES_EDE_CBC"),
            List.of("TLSv1", "TLSv1.1", "TLS_RSA_*", "3DES_EDE_CBC", "RC4"));

    public static void main(String[] args) throws Exception {
        int level = Integer.parseInt(args[0]);
        Map<String, String> env = readEnv(Path.of(args[1]));

        String key = "jdk.tls.disabledAlgorithms";
        // As the API's ZDROID_DB_LEGACY_TLS does: Java offers 3DES / RC4 suites and SSL 3.0 only when listed.
        String tripleDes = "SSL_RSA_WITH_3DES_EDE_CBC_SHA,TLS_ECDHE_RSA_WITH_3DES_EDE_CBC_SHA,SSL_DHE_RSA_WITH_3DES_EDE_CBC_SHA";
        String rc4 = "SSL_RSA_WITH_RC4_128_SHA,SSL_RSA_WITH_RC4_128_MD5,TLS_ECDHE_RSA_WITH_RC4_128_SHA";
        String modern = "TLS_AES_256_GCM_SHA384,TLS_AES_128_GCM_SHA256,TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,"
                + "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA,TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,"
                + "TLS_RSA_WITH_AES_256_CBC_SHA,TLS_RSA_WITH_AES_128_CBC_SHA,TLS_EMPTY_RENEGOTIATION_INFO_SCSV";
        if (level == 3) {
            System.setProperty("jdk.tls.client.cipherSuites", modern + "," + tripleDes);
        } else if (level >= 4) {
            System.setProperty("jdk.tls.client.cipherSuites", modern + "," + tripleDes + "," + rc4);
        }
        if (level >= LEVELS.size()) {
            System.setProperty("jdk.tls.client.protocols", "TLSv1.3,TLSv1.2,TLSv1.1,TLSv1,SSLv3");
            Security.setProperty(key, "");
        } else {
            List<String> allow = LEVELS.get(level);
            Security.setProperty(key, Arrays.stream(Security.getProperty(key).split(","))
                    .map(String::trim).filter(s -> !s.isEmpty() && !allow.contains(s))
                    .collect(Collectors.joining(", ")));
        }

        String url = env.get("ZDROID_DB_URL");
        if (url == null) {
            System.out.println("ZDROID_DB_URL is not in " + args[1]);
            return;
        }
        if (!url.contains("loginTimeout")) {
            url = (url.endsWith(";") ? url : url + ";") + "loginTimeout=15;";
        }
        try (Connection c = DriverManager.getConnection(url, env.get("ZDROID_DB_USER"), env.get("ZDROID_DB_PASSWORD"));
             ResultSet rs = c.createStatement().executeQuery(
                     "SELECT CAST(SERVERPROPERTY('ProductVersion') AS VARCHAR(50)), @@VERSION")) {
            rs.next();
            System.out.println("CONNECTED. SQL Server " + rs.getString(1));
            System.out.println(rs.getString(2).replaceAll("\\s+", " ").trim());
        } catch (Exception e) {
            Throwable t = e;
            while (t.getCause() != null && t.getCause() != t) {
                t = t.getCause();
            }
            System.out.println("FAILED: " + oneLine(e.getMessage())
                    + (t != e ? " | cause: " + t.getClass().getSimpleName() + ": " + oneLine(t.getMessage()) : ""));
        }
    }

    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    /** KEY=value lines; # comments and blank lines skipped; the value is taken as written. */
    static Map<String, String> readEnv(Path file) throws Exception {
        Map<String, String> m = new HashMap<>();
        for (String line : Files.readAllLines(file)) {
            String l = line.strip();
            int eq = l.indexOf('=');
            if (l.isEmpty() || l.startsWith("#") || eq < 1) {
                continue;
            }
            m.put(l.substring(0, eq).trim(), l.substring(eq + 1).trim());
        }
        return m;
    }
}
