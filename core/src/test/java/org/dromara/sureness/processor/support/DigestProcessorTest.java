package org.dromara.sureness.processor.support;

import org.dromara.sureness.processor.exception.IncorrectCredentialsException;
import org.dromara.sureness.processor.exception.NeedDigestInfoException;
import org.dromara.sureness.provider.DefaultAccount;
import org.dromara.sureness.provider.SurenessAccount;
import org.dromara.sureness.provider.SurenessAccountProvider;
import org.dromara.sureness.subject.Subject;
import org.dromara.sureness.subject.support.DigestSubject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link DigestProcessor}, including concurrent digest verification.
 */
public class DigestProcessorTest {

    private static final String REALM = "sureness_realm";
    private static final String QOP = "auth";
    private static final String NONCE = "test-nonce-123";
    private static final String NC = "00000001";
    private static final String CNONCE = "client-nonce";
    private static final String METHOD = "GET";
    private static final String URI = "/api/v1/resource";

    @Test
    public void authenticatedWithValidAndInvalidCredentials() {
        DigestProcessor processor = newProcessor();
        String response = computeDigestResponse("user-0", "pass-0", REALM, METHOD, URI, NONCE, NC, CNONCE, QOP);
        DigestSubject valid = DigestSubject.builder("user-0", response)
                .setRealm(REALM)
                .setNonce(NONCE)
                .setQop(QOP)
                .setNc(NC)
                .setCnonce(CNONCE)
                .setHttpMethod(METHOD)
                .setUri(URI)
                .build();

        Subject result = processor.authenticated(valid);
        assertEquals(Collections.singletonList("role1"), result.getOwnRoles());

        DigestSubject invalid = DigestSubject.builder("user-0", "00000000000000000000000000000000")
                .setRealm(REALM)
                .setNonce(NONCE)
                .setQop(QOP)
                .setNc(NC)
                .setCnonce(CNONCE)
                .setHttpMethod(METHOD)
                .setUri(URI)
                .build();
        assertThrows(IncorrectCredentialsException.class, () -> processor.authenticated(invalid));
    }

    @Test
    public void authenticatedMissingCredentialsThrowsNeedDigestInfo() {
        DigestProcessor processor = newProcessor();
        DigestSubject missing = DigestSubject.builder(null, null).build();
        assertThrows(NeedDigestInfoException.class, () -> processor.authenticated(missing));
    }

    @Test
    public void authenticatedIsThreadSafeUnderConcurrency() throws Exception {
        DigestProcessor processor = newProcessor();
        int threads = 16;
        int iterationsPerThread = 200;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int t = 0; t < threads; t++) {
                final int threadId = t;
                futures.add(executor.submit(() -> {
                    String username = "user-" + threadId;
                    String password = "pass-" + threadId;
                    String expectedResponse = computeDigestResponse(
                            username, password, REALM, METHOD, URI, NONCE, NC, CNONCE, QOP);
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                    for (int i = 0; i < iterationsPerThread; i++) {
                        DigestSubject subject = DigestSubject.builder(username, expectedResponse)
                                .setRealm(REALM)
                                .setNonce(NONCE)
                                .setQop(QOP)
                                .setNc(NC)
                                .setCnonce(CNONCE)
                                .setHttpMethod(METHOD)
                                .setUri(URI)
                                .build();
                        Subject authenticated = processor.authenticated(subject);
                        assertEquals(Collections.singletonList("role1"), authenticated.getOwnRoles());
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static DigestProcessor newProcessor() {
        DigestProcessor processor = new DigestProcessor();
        processor.setAccountProvider(new SurenessAccountProvider() {
            @Override
            public SurenessAccount loadAccount(String appId) {
                String suffix = appId.replace("user-", "");
                return DefaultAccount.builder(appId)
                        .setPassword("pass-" + suffix)
                        .setOwnRoles(Collections.singletonList("role1"))
                        .setDisabledAccount(false)
                        .setExcessiveAttempts(false)
                        .build();
            }
        });
        return processor;
    }

    private static String computeDigestResponse(String username, String password, String realm,
                                                String method, String uri, String nonce,
                                                String nc, String cnonce, String qop) {
        String a1 = md5(username + ":" + realm + ":" + password);
        String a2 = md5(method + ":" + uri);
        return md5(a1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + a2);
    }

    private static String md5(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
