package az.inci.zdroid.api.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import az.inci.zdroid.api.common.LegacyTls.Level;
import org.junit.jupiter.api.Test;

class LegacyTlsTest {

    static final String JAVA25 = "SSLv3, TLSv1, TLSv1.1, DTLSv1.0, RC4, DES,  MD5withRSA, DH keySize < 1024, EC keySize < 224, "
            + "3DES_EDE_CBC, anon, NULL,  ECDH, TLS_RSA_*, rsa_pkcs1_sha1 usage HandshakeSignature,  "
            + "ecdsa_sha1 usage HandshakeSignature, dsa_sha1 usage HandshakeSignature";
    static final String REST = "MD5withRSA, DH keySize < 1024, EC keySize < 224, anon, NULL, ECDH, "
            + "rsa_pkcs1_sha1 usage HandshakeSignature, ecdsa_sha1 usage HandshakeSignature, dsa_sha1 usage HandshakeSignature";

    @Test
    void sha1AllowsOnlyRsaSha1HandshakeSignatures() {
        assertEquals("SSLv3, TLSv1, TLSv1.1, DTLSv1.0, RC4, DES, MD5withRSA, DH keySize < 1024, EC keySize < 224, 3DES_EDE_CBC, "
                        + "anon, NULL, ECDH, TLS_RSA_*, ecdsa_sha1 usage HandshakeSignature, dsa_sha1 usage HandshakeSignature",
                LegacyTls.relaxed(JAVA25, Level.SHA1));
        assertEquals(Level.SHA1, Level.of("SHA1"));
    }

    @Test
    void eachLevelRemovesOnlyItsOwnEntries() {
        assertEquals("SSLv3, DTLSv1.0, RC4, DES, MD5withRSA, DH keySize < 1024, EC keySize < 224, 3DES_EDE_CBC, anon, NULL, "
                        + "ECDH, rsa_pkcs1_sha1 usage HandshakeSignature, ecdsa_sha1 usage HandshakeSignature, "
                        + "dsa_sha1 usage HandshakeSignature",
                LegacyTls.relaxed(JAVA25, Level.TRUE));
        assertEquals("SSLv3, DTLSv1.0, RC4, DES, " + REST, LegacyTls.relaxed(JAVA25, Level._3DES));
        assertEquals("SSLv3, DTLSv1.0, DES, " + REST, LegacyTls.relaxed(JAVA25, Level.RC4));
        assertEquals("", LegacyTls.relaxed(JAVA25, Level.ALL));
    }

    @Test
    void valuesAreReadCaseInsensitivelyAndBadOnesStopTheStart() {
        assertNull(Level.of(null));
        assertNull(Level.of(" "));
        assertNull(Level.of("false"));
        assertEquals(Level.TRUE, Level.of("true"));
        assertEquals(Level.TLS1, Level.of("tls1"));
        assertEquals(Level._3DES, Level.of("3DES"));
        assertEquals(Level.RC4, Level.of("rc4"));
        assertEquals(Level.ALL, Level.of(" all "));
        assertThrows(IllegalArgumentException.class, () -> Level.of("yes"));
    }

    @Test
    void anEmptyOrMissingListStaysEmpty() {
        assertEquals("", LegacyTls.relaxed(null, Level.TRUE));
        assertEquals("", LegacyTls.relaxed("TLSv1, TLSv1.1", Level.TRUE));
    }
}
