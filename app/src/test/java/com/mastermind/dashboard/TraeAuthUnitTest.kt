package com.mastermind.dashboard

import com.mastermind.dashboard.data.remote.provider.TraeAuthManager
import com.mastermind.dashboard.data.remote.provider.TraeLoopbackServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TraeAuthUnitTest {

    @Test
    fun sessionBuildsNewProtocolAuthorizeUrl() {
        val session = TraeAuthManager.createSession(
            deviceIdRaw = "2948255495759947",
            callbackUrl = "http://127.0.0.1:34567/authorize",
            clientIdRaw = "",
            versionRaw = "",
        )
        val url = session.authorizeUrl
        assertTrue(url.startsWith("https://www.trae.cn/authorization?"))
        assertTrue(url.contains("client_id=ono9krqynydwx5"))
        assertTrue(!url.contains("client_id=&"))
        assertTrue(url.contains("auth_from=trae"))
        assertTrue(url.contains("auth_type=local"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("code_challenge="))
        assertTrue(url.contains("port%3A%2F%2F") || url.contains("http%3A%2F%2F127.0.0.1%3A34567"))
        assertEquals(128, session.machineId.length)
        assertTrue(session.privateKeyPem.contains("BEGIN PRIVATE KEY"))
    }

    @Test
    fun parseUserJwtCallbackFromUrl() {
        val jwt = """{"Token":"jwt_access_token","RefreshToken":"rt_value_1","TokenExpireAt":1798200000}"""
        val userInfo = """{"UserInfo":{"UserID":"778899","Name":"tester"}}"""
        val encodedJwt = URLEncoder.encode(jwt, "UTF-8")
        val encodedInfo = URLEncoder.encode(userInfo, "UTF-8")
        val rawUrl = "http://127.0.0.1:32123/authorize?userJwt=$encodedJwt&userInfo=$encodedInfo&host=https%3A%2F%2Fconsole.enterprise.trae.cn"
        val cb = TraeAuthManager.parseCallback(rawUrl)
        assertEquals("jwt_access_token", cb.accessToken)
        assertEquals("rt_value_1", cb.refreshToken)
        assertEquals(1798200000000L, cb.expiresAtMs)
        assertEquals("778899", cb.userId)
        assertEquals("https://console.enterprise.trae.cn", cb.host)
        assertTrue(cb.hasDirectToken)
    }

    @Test
    fun parseAuthCodeInfoAndBareCodeAndRawJson() {
        val inner = """{"AuthCode":"auth_code_xyz_001"}"""
        val encoded = URLEncoder.encode(URLEncoder.encode(inner, "UTF-8"), "UTF-8")
        val cb1 = TraeAuthManager.parseCallback("http://localhost:9999/authorize?authCodeInfo=$encoded")
        assertEquals("auth_code_xyz_001", cb1.authCode)

        val cb2 = TraeAuthManager.parseCallback("http://127.0.0.1:8080/authorize?code=plain_code_2")
        assertEquals("plain_code_2", cb2.authCode)

        val cb3 = TraeAuthManager.parseCallback("""{"Token":"direct_json_tok","RefreshToken":"rt_json"}""")
        assertEquals("direct_json_tok", cb3.accessToken)
        assertEquals("rt_json", cb3.refreshToken)
    }

    @Test
    fun loopbackServerReceivesBrowserRedirect() {
        val latch = CountDownLatch(1)
        var received = ""
        val server = TraeLoopbackServer()
        try {
            val cbUrl = server.start { url ->
                received = url
                latch.countDown()
            }
            assertTrue(cbUrl.startsWith("http://127.0.0.1:"))
            val cbWithParams = cbUrl + "?code=loopback_test_code_123"
            val conn = URL(cbWithParams).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            assertEquals(200, conn.responseCode)
            val body = conn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            conn.disconnect()
            assertTrue(body.contains("授权回调已接收"))
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            assertEquals(cbWithParams, received)
        } finally {
            server.stop()
        }
    }
}
