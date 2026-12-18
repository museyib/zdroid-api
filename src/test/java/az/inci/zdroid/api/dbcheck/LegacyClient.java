package az.inci.zdroid.api.dbcheck;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Talks to the local legacy test copy (tools/start-legacy-copy.ps1) the way the old app did:
 * every query value 3DES-encrypted, uploads as a raw JSON body, some answers encrypted.
 */
final class LegacyClient {

    private static final byte[] KEY = "123456789987654321456321".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] IV = "85749637".getBytes(StandardCharsets.US_ASCII);

    private final String url;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    LegacyClient(String url) {
        this.url = url;
    }

    /** A GET action; empty values are sent too, as the app did. */
    String call(String action, String user, Map<String, String> params) throws Exception {
        return send(action, user, params, null);
    }

    /** A POST action with a raw body (the uploads: createSaleDoc, sendInvoicePayments, ...). */
    String post(String action, String user, Map<String, String> params, String body) throws Exception {
        return send(action, user, params, body);
    }

    private String send(String action, String user, Map<String, String> params, String body) throws Exception {
        Map<String, String> all = new LinkedHashMap<>();
        all.put("action", action);
        all.put("user", user);
        all.put("psw", "x-292");   // the test copy does not check passwords; 292 is the app token
        all.put("is_test", "1");
        params.forEach((k, v) -> all.put(k, v == null ? "" : v));
        StringBuilder q = new StringBuilder(url).append('?');
        for (Map.Entry<String, String> e : all.entrySet()) {
            q.append(e.getKey()).append('=')
                    .append(URLEncoder.encode(crypt(Cipher.ENCRYPT_MODE, e.getValue()), StandardCharsets.UTF_8)).append('&');
        }
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(q.toString())).timeout(Duration.ofSeconds(120));
        if (body != null) {
            req.header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        HttpResponse<String> r = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String text = r.body().trim();
        if (!text.isEmpty() && "[{<".indexOf(text.charAt(0)) < 0) {
            try {
                text = crypt(Cipher.DECRYPT_MODE, text);
            } catch (IllegalArgumentException | java.security.GeneralSecurityException notEncrypted) {
                // plain text answer
            }
        }
        return text;
    }

    static String crypt(int mode, String text) throws Exception {
        Cipher c = Cipher.getInstance("DESede/CBC/PKCS5Padding");
        c.init(mode, new SecretKeySpec(KEY, "DESede"), new IvParameterSpec(IV));
        if (mode == Cipher.ENCRYPT_MODE) {
            return Base64.getEncoder().encodeToString(c.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        }
        return new String(c.doFinal(Base64.getDecoder().decode(text)), StandardCharsets.UTF_8);
    }
}
