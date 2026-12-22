package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartbuilding.entities.PushSubscription;
import com.smartbuilding.repositories.PushSubscriptionRepository;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Security;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import nl.martijndwars.webpush.Notification;
import org.apache.http.HttpResponse;
import org.apache.http.HttpVersion;
import org.apache.http.message.BasicHttpResponse;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Nettoyage des abonnements Push après un envoi : supprimés quand le service Push les déclare définitivement
 * invalides (404, 410 : expiré, désabonné, remplacé après rotation de la clé VAPID), conservés sinon.
 * Clés de TEST générées à la volée ; aucun envoi réseau (service Push simulé).
 */
class PushServiceCleanupTest {

    @BeforeAll
    static void provider() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    /** Service Push simulé : répond le code HTTP demandé, sans réseau. */
    static final class StubWebPush extends nl.martijndwars.webpush.PushService {
        private final int status;
        int sent;

        StubWebPush(int status) {
            this.status = status;
        }

        @Override
        public HttpResponse send(Notification notification) {
            sent++;
            return new BasicHttpResponse(HttpVersion.HTTP_1_1, status, "test");
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Clé p256dh valide (point P-256 non compressé) et secret auth de 16 octets, comme un navigateur. */
    private static PushSubscription subscription(String endpoint) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        ECPublicKey key = (ECPublicKey) generator.generateKeyPair().getPublic();
        byte[] x = unsigned32(key.getW().getAffineX().toByteArray());
        byte[] y = unsigned32(key.getW().getAffineY().toByteArray());
        byte[] point = new byte[65];
        point[0] = 4;
        System.arraycopy(x, 0, point, 1, 32);
        System.arraycopy(y, 0, point, 33, 32);
        byte[] auth = new byte[16];
        new SecureRandom().nextBytes(auth);
        PushSubscription s = new PushSubscription();
        s.setEndpoint(endpoint);
        s.setP256dh(base64Url(point));
        s.setAuth(base64Url(auth));
        s.setRoomId("101");
        return s;
    }

    private static byte[] unsigned32(byte[] value) {
        byte[] out = new byte[32];
        int copy = Math.min(32, value.length);
        System.arraycopy(value, value.length - copy, out, 32 - copy, copy);
        return out;
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    @ParameterizedTest(name = "HTTP {0} -> supprimé : {1}")
    @CsvSource({"201, false", "404, true", "410, true", "401, false", "403, false", "429, false", "500, false"})
    void subscriptionIsDeletedOnlyWhenDefinitivelyInvalid(int status, boolean deleted) throws Exception {
        Map<String, PushSubscription> store = new LinkedHashMap<>();
        PushSubscription s = subscription("https://push.example.test/" + status);
        store.put(s.getEndpoint(), s);
        PushSubscriptionRepository repository = (PushSubscriptionRepository) Proxy.newProxyInstance(
                PushSubscriptionRepository.class.getClassLoader(), new Class<?>[] {PushSubscriptionRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "deleteById" -> { store.remove((String) args[0]); yield null; }
                    case "findById" -> Optional.ofNullable(store.get((String) args[0]));
                    case "toString" -> "dépôt de test";
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        PushService service = new PushService();
        StubWebPush webPush = new StubWebPush(status);
        inject(service, "repository", repository);
        inject(service, "webPush", webPush);
        // JSON-B minimal (sérialisation de la charge utile seulement) : pas d'implémentation dans core en test.
        inject(service, "jsonb", Proxy.newProxyInstance(jakarta.json.bind.Jsonb.class.getClassLoader(),
                new Class<?>[] {jakarta.json.bind.Jsonb.class}, (proxy, method, args) -> "toJson".equals(method.getName()) ? "{}" : null));

        Method send = PushService.class.getDeclaredMethod("sendPush", PushSubscription.class, String.class,
                String.class, String.class);
        send.setAccessible(true);
        send.invoke(service, s, "Incident", "Test", "/incidents");

        assertEquals(1, webPush.sent, "une tentative d'envoi");
        if (deleted) {
            assertFalse(store.containsKey(s.getEndpoint()), "abonnement définitivement invalide supprimé");
        } else {
            assertTrue(store.containsKey(s.getEndpoint()), "abonnement conservé");
        }
    }

    @Test
    void payload_opensTheAlertsPage_evenWhenThePwaIsClosed() {
        @SuppressWarnings("unchecked")
        Map<String, Object> notification = (Map<String, Object>) PushService
                .notificationPayload("ALERTE : FIRE", "Salle 101", PushService.ALERTS_URL).get("notification");
        assertEquals("ALERTE : FIRE", notification.get("title"));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) notification.get("data");
        assertEquals("/alerts", data.get("url"));
        assertEquals(Map.of("default", Map.of("operation", "navigateLastFocusedOrOpen", "url", "/alerts")),
                data.get("onActionClick"));
    }

    @Test
    void sendTest_onlyToAKnownSubscription_andReportsThePushServiceStatus() throws Exception {
        Map<String, PushSubscription> store = new LinkedHashMap<>();
        PushSubscription s = subscription("https://push.example.test/demo");
        store.put(s.getEndpoint(), s);
        PushSubscriptionRepository repository = (PushSubscriptionRepository) Proxy.newProxyInstance(
                PushSubscriptionRepository.class.getClassLoader(), new Class<?>[] {PushSubscriptionRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.ofNullable(store.get((String) args[0]));
                    case "deleteById" -> { store.remove((String) args[0]); yield null; }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        PushService service = new PushService();
        StubWebPush webPush = new StubWebPush(201);
        inject(service, "repository", repository);
        inject(service, "webPush", webPush);
        inject(service, "jsonb", Proxy.newProxyInstance(jakarta.json.bind.Jsonb.class.getClassLoader(),
                new Class<?>[] {jakarta.json.bind.Jsonb.class}, (proxy, method, args) -> "toJson".equals(method.getName()) ? "{}" : null));

        assertEquals(0, service.sendTest("https://push.example.test/inconnu"), "abonnement inconnu : rien n'est envoyé");
        assertEquals(0, service.sendTest(" "));
        assertEquals(0, webPush.sent);
        assertEquals(201, service.sendTest(s.getEndpoint()));
        assertEquals(1, webPush.sent, "un seul envoi, au seul abonnement indiqué");
    }
}
