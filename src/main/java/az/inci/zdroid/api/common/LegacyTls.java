package az.inci.zdroid.api.common;

import java.security.Security;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;

/**
 * Lets the JVM talk the old TLS an ERP on an old SQL Server (2008, 2008 R2, or 2012 without the TLS 1.2
 * updates; on an old Windows Server even older ciphers) offers. Java 25 refuses those by default, and the
 * SQL Server driver uses TLS for the login even with {@code encrypt=false}, so without this the connection
 * fails with "SQL Server did not return a response".
 *
 * <p>{@code ZDROID_DB_LEGACY_TLS} (environment or .env), from least to most permissive:
 * <ul>
 *   <li>{@code sha1}: only RSA + SHA-1 handshake signatures ({@code rsa_pkcs1_sha1}), for a server that talks
 *       TLS 1.2 with modern ciphers but signs its key exchange with SHA-1 (older Windows / SQL Server with the
 *       TLS 1.2 update). Java 25 does not offer it, so such a server closes the connection. The production ERP
 *       server needs exactly this (seen 2026-12-17: TLSv1.2, TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA384, rsa_pkcs1_sha1);</li>
 *   <li>{@code true}: TLS 1.0 / 1.1 and TLS_RSA cipher suites;</li>
 *   <li>{@code 3des}: also 3DES cipher suites;</li>
 *   <li>{@code rc4}: also RC4 cipher suites;</li>
 *   <li>{@code all}: nothing disabled at all (SSL 3.0 too). Only to find out what the server needs.</li>
 * </ul>
 * Off when unset or {@code false}. It runs once the configuration (and .env) is read and before anything
 * opens a TLS connection: the JDK reads the list on first use. It applies to the whole JVM.
 */
public final class LegacyTls implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    static final String PROPERTY = "jdk.tls.disabledAlgorithms";

    /** What each level allows again, by value of ZDROID_DB_LEGACY_TLS. */
    enum Level {
        SHA1(List.of("rsa_pkcs1_sha1 usage HandshakeSignature"), List.of()),
        TRUE(List.of("TLSv1", "TLSv1.1", "TLS_RSA_*"), List.of()),
        TLS1(TRUE.allowed, List.of()),
        _3DES(List.of("TLSv1", "TLSv1.1", "TLS_RSA_*", "3DES_EDE_CBC"), Suites.TRIPLE_DES),
        RC4(List.of("TLSv1", "TLSv1.1", "TLS_RSA_*", "3DES_EDE_CBC", "RC4"), Suites.RC4_AND_3DES),
        ALL(null, Suites.RC4_AND_3DES);

        final List<String> allowed;
        /** Suites Java does not offer even when allowed; added after its own when not empty. */
        final List<String> extraSuites;

        Level(List<String> allowed, List<String> extraSuites) {
            this.allowed = allowed;
            this.extraSuites = extraSuites;
        }

        /** Null when off. */
        static Level of(String value) {
            String v = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
            if (v.isEmpty() || v.equals("FALSE")) {
                return null;
            }
            for (Level l : values()) {
                if (l.name().replace("_", "").equals(v)) {
                    return l;
                }
            }
            throw new IllegalArgumentException("ZDROID_DB_LEGACY_TLS must be false, sha1, true, 3des, rc4 or all, not '" + value + "'.");
        }
    }

    /** Cipher-suite lists for jdk.tls.client.cipherSuites, which replaces Java's own list. */
    static final class Suites {
        /** Java 25's default client suites, in its order, so modern servers still get modern ones. */
        static final List<String> JAVA_DEFAULT = List.of(
                "TLS_AES_256_GCM_SHA384", "TLS_AES_128_GCM_SHA256", "TLS_CHACHA20_POLY1305_SHA256",
                "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384", "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
                "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256", "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
                "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
                "TLS_DHE_RSA_WITH_AES_256_GCM_SHA384", "TLS_DHE_RSA_WITH_CHACHA20_POLY1305_SHA256",
                "TLS_DHE_RSA_WITH_AES_128_GCM_SHA256", "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA384",
                "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA384", "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA256",
                "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256", "TLS_DHE_RSA_WITH_AES_256_CBC_SHA256",
                "TLS_DHE_RSA_WITH_AES_128_CBC_SHA256", "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA",
                "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA", "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA",
                "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA", "TLS_DHE_RSA_WITH_AES_256_CBC_SHA", "TLS_DHE_RSA_WITH_AES_128_CBC_SHA",
                "TLS_RSA_WITH_AES_256_GCM_SHA384", "TLS_RSA_WITH_AES_128_GCM_SHA256", "TLS_RSA_WITH_AES_256_CBC_SHA256",
                "TLS_RSA_WITH_AES_128_CBC_SHA256", "TLS_RSA_WITH_AES_256_CBC_SHA", "TLS_RSA_WITH_AES_128_CBC_SHA",
                "TLS_EMPTY_RENEGOTIATION_INFO_SCSV");
        static final List<String> TRIPLE_DES = List.of(
                "SSL_RSA_WITH_3DES_EDE_CBC_SHA", "TLS_ECDHE_RSA_WITH_3DES_EDE_CBC_SHA", "SSL_DHE_RSA_WITH_3DES_EDE_CBC_SHA");
        static final List<String> RC4_AND_3DES = java.util.stream.Stream.concat(TRIPLE_DES.stream(), java.util.stream.Stream.of(
                "SSL_RSA_WITH_RC4_128_SHA", "SSL_RSA_WITH_RC4_128_MD5", "TLS_ECDHE_RSA_WITH_RC4_128_SHA")).toList();

        static String with(List<String> extra) {
            return java.util.stream.Stream.concat(JAVA_DEFAULT.stream(), extra.stream()).collect(Collectors.joining(","));
        }
    }

    private static final Logger log = LoggerFactory.getLogger(LegacyTls.class);

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        Level level = Level.of(event.getEnvironment().getProperty("ZDROID_DB_LEGACY_TLS"));
        if (level == null) {
            return;
        }
        Security.setProperty(PROPERTY, relaxed(Security.getProperty(PROPERTY), level));
        // Java does not offer 3DES and RC4 suites, nor SSL 3.0, even when allowed: they must be listed.
        if (!level.extraSuites.isEmpty()) {
            System.setProperty("jdk.tls.client.cipherSuites", Suites.with(level.extraSuites));
        }
        if (level == Level.ALL) {
            System.setProperty("jdk.tls.client.protocols", "TLSv1.3,TLSv1.2,TLSv1.1,TLSv1,SSLv3");
        }
        log.warn("ZDROID_DB_LEGACY_TLS={}: old TLS allowed in this JVM, for an old SQL Server. Disabled TLS algorithms now: [{}]{}{}",
                level.name().replace("_", "").toLowerCase(Locale.ROOT), Security.getProperty(PROPERTY),
                level.extraSuites.isEmpty() ? "" : "; also offering " + level.extraSuites,
                level == Level.ALL ? "; protocols down to SSLv3" : "");
    }

    /** The disabled list without what [level] allows; everything else stays disabled. */
    static String relaxed(String disabled, Level level) {
        if (disabled == null || level.allowed == null) {
            return "";
        }
        return Arrays.stream(disabled.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !level.allowed.contains(s))
                .collect(Collectors.joining(", "));
    }
}
