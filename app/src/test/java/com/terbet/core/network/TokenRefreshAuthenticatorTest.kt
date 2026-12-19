package com.terbet.core.network

import com.sun.net.httpserver.HttpServer
import com.terbet.core.datastore.EncryptedSecretBlob
import com.terbet.core.network.auth.AuthRefreshGateway
import com.terbet.core.network.auth.TokenRefreshAuthenticator
import com.terbet.core.network.auth.TokenRefreshOutcome
import com.terbet.core.security.AuthSessionSnapshot
import com.terbet.core.security.AuthState
import com.terbet.core.security.TokenCipher
import com.terbet.core.security.TokenVault
import com.terbet.core.security.TokenVaultStorage
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TokenRefreshAuthenticatorTest {

    private class InMemoryTokenStorage : TokenVaultStorage {
        private val map = ConcurrentHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
        override fun clearKeys(keys: Collection<String>) {
            keys.forEach { map.remove(it) }
        }
    }

    private class PassthroughCipher : TokenCipher {
        override fun encrypt(plaintext: String): EncryptedSecretBlob =
            EncryptedSecretBlob(ciphertextBase64 = plaintext, ivBase64 = "test-iv")

        override fun decrypt(blob: EncryptedSecretBlob): String = blob.ciphertextBase64
    }

    private fun seededVault(
        accessToken: String = "old-access-token",
        refreshToken: String = "old-refresh-token"
    ): TokenVault {
        val vault = TokenVault(
            storage = InMemoryTokenStorage(),
            cipher = PassthroughCipher(),
            clockMs = { 1_700_000_000_000L }
        )
        vault.saveLoginSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            offlineEntitlementToken = "",
            session = AuthSessionSnapshot(
                userId = 42L,
                username = "tester",
                userEmail = "tester@terbet.app",
                planName = "Pro",
                subscriptionStatus = "ACTIVE",
                isEntitled = true
            )
        )
        return vault
    }

    @Test
    fun concurrent401Responses_triggerSingleFlightRefreshAndAllRequestsRetryWithNewToken() {
        val vault = seededVault()
        val refreshCount = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/terbet-api/v1/protected/") { exchange ->
            val auth = exchange.requestHeaders.getFirst("Authorization")
            val (status, body) = if (auth == "Bearer fresh-access-token") {
                200 to """{"ok":true}"""
            } else {
                401 to """{"detail":"token_expired"}"""
            }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.executor = Executors.newFixedThreadPool(4)
        server.start()

        try {
            val authenticator = TokenRefreshAuthenticator(
                tokenVault = vault,
                refreshGateway = AuthRefreshGateway { incomingRefresh ->
                    assertEquals("old-refresh-token", incomingRefresh)
                    refreshCount.incrementAndGet()
                    delay(120L) // Hold mutex briefly so all 3 concurrent 401s pile up
                    TokenRefreshOutcome.Refreshed(
                        accessToken = "fresh-access-token",
                        refreshToken = "fresh-refresh-token",
                        offlineEntitlementToken = null
                    )
                }
            )

            val client = OkHttpClient.Builder()
                .authenticator(authenticator)
                .build()

            val url = "http://127.0.0.1:${server.address.port}/terbet-api/v1/protected/"
            val startGate = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(3)

            val futures = (1..3).map {
                pool.submit(Callable {
                    startGate.await(5, TimeUnit.SECONDS)
                    val req = Request.Builder()
                        .url(url)
                        .header("Authorization", "Bearer old-access-token")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp -> resp.code }
                })
            }

            startGate.countDown()
            val statusCodes = futures.map { it.get(10, TimeUnit.SECONDS) }
            pool.shutdownNow()

            assertEquals(listOf(200, 200, 200), statusCodes)
            assertEquals(1, refreshCount.get())
            assertEquals("fresh-access-token", vault.getAccessToken())
            assertEquals("fresh-refresh-token", vault.getRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshReturnsSubscriptionExpired_marksSubscriptionExpiredWithoutWipingSession() {
        val vault = seededVault()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/terbet-api/v1/protected/") { exchange ->
            val bytes = """{"detail":"expired"}""".toByteArray()
            exchange.sendResponseHeaders(401, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val authenticator = TokenRefreshAuthenticator(
                tokenVault = vault,
                refreshGateway = AuthRefreshGateway {
                    TokenRefreshOutcome.SubscriptionExpired("Subscription period ended")
                }
            )
            val client = OkHttpClient.Builder().authenticator(authenticator).build()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.address.port}/terbet-api/v1/protected/")
                .header("Authorization", "Bearer old-access-token")
                .get()
                .build()

            val code = client.newCall(req).execute().use { it.code }
            assertEquals(401, code)
            assertTrue(vault.authState.value is AuthState.SubscriptionExpired)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshReturnsUnauthorized_keepsSessionSignedInAndFlagsCloudSyncReauth() {
        val vault = seededVault()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/terbet-api/v1/protected/") { exchange ->
            val bytes = """{"detail":"revoked"}""".toByteArray()
            exchange.sendResponseHeaders(401, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val authenticator = TokenRefreshAuthenticator(
                tokenVault = vault,
                refreshGateway = AuthRefreshGateway { TokenRefreshOutcome.Unauthorized }
            )
            val client = OkHttpClient.Builder().authenticator(authenticator).build()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.address.port}/terbet-api/v1/protected/")
                .header("Authorization", "Bearer old-access-token")
                .get()
                .build()

            val code = client.newCall(req).execute().use { it.code }
            assertEquals(401, code)
            assertTrue(vault.authState.value is AuthState.Authenticated)
            assertTrue(vault.cloudSyncNeedsReauth.value)
            assertEquals("old-access-token", vault.getAccessToken())
            assertEquals("old-refresh-token", vault.getRefreshToken())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun repeated401AfterRefresh_stopsRetryingWithoutWipingSession() {
        val vault = seededVault()
        val refreshCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/terbet-api/v1/protected/") { exchange ->
            val bytes = """{"detail":"still_unauthorized_here"}""".toByteArray()
            exchange.sendResponseHeaders(401, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val authenticator = TokenRefreshAuthenticator(
                tokenVault = vault,
                refreshGateway = AuthRefreshGateway {
                    refreshCount.incrementAndGet()
                    TokenRefreshOutcome.Refreshed(
                        accessToken = "fresh-access-token",
                        refreshToken = "fresh-refresh-token",
                        offlineEntitlementToken = null
                    )
                }
            )
            val client = OkHttpClient.Builder().authenticator(authenticator).build()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.address.port}/terbet-api/v1/protected/")
                .header("Authorization", "Bearer old-access-token")
                .get()
                .build()

            val code = client.newCall(req).execute().use { it.code }
            assertEquals(401, code)
            assertEquals(1, refreshCount.get())
            assertTrue(vault.authState.value is AuthState.Authenticated)
            assertEquals("fresh-access-token", vault.getAccessToken())
            assertEquals("fresh-refresh-token", vault.getRefreshToken())
        } finally {
            server.stop(0)
        }
    }
}

