package mx.edu.orizaba.nahuatlcorpus.goals.integration

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.core.WireMockConfiguration
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.UUID
import kotlin.test.*
import kotlinx.serialization.json.*
import mx.edu.orizaba.nahuatlcorpus.goals.application.Envelope
import mx.edu.orizaba.nahuatlcorpus.goals.application.GoalsEvents
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.JSON_API_MEDIA_TYPE
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = ["goals.kafka.enabled=false"])
@Import(GoalsApiIT.SummaryClock::class)
class GoalsApiIT {
    @LocalServerPort private var port = 0
    @Autowired private lateinit var events: GoalsEvents

    @Test
    fun onlyAnActiveContributorOrSpecialistCanReadTheirProgress() {
        val user = UUID.randomUUID()
        val at = fixedNow.toString()
        val snapshot = Envelope(UUID.randomUUID().toString(), "UserRegistered", 1, at, buildJsonObject {
            put("userId", user.toString())
            putJsonArray("roles") { add("CONTRIBUTOR"); add("SPECIALIST") }
            put("status", "ACTIVE")
            put("createdAt", at)
        })
        events.accept("identity.users", user.toString(), Json.encodeToString(snapshot))
        fun request(token: String?, query: String = ""): HttpResponse<String> =
            HttpClient.newHttpClient().use { client ->
                val builder = HttpRequest.newBuilder(URI.create("http://localhost:$port/api/v1/goals/me$query"))
                    .header("Accept", JSON_API_MEDIA_TYPE).header("X-Request-Id", "abc12345-goals")
                token?.let { builder.header("Authorization", "Bearer $it") }
                client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
            }

        fun HttpResponse<String>.document(status: Int): JsonObject {
            assertEquals(status, statusCode())
            assertEquals(JSON_API_MEDIA_TYPE, headers().firstValue("Content-Type").orElse("").substringBefore(';'))
            assertEquals("abc12345-goals", headers().firstValue("X-Request-Id").orElseThrow())
            return Json.parseToJsonElement(body()).jsonObject
        }
        fun JsonObject.errorCode() = getValue("errors").jsonArray.single().jsonObject.getValue("code").jsonPrimitive.content

        assertEquals("AUTHENTICATION_REQUIRED", request(null).document(401).errorCode())
        assertEquals("INSUFFICIENT_ROLE", request(token(user, "ADMIN")).document(403).errorCode())
        assertEquals("INSUFFICIENT_ROLE", request(token(UUID.randomUUID(), "CONTRIBUTOR")).document(403).errorCode())
        assertEquals("UNSUPPORTED_QUERY_PARAMETER", request(token(user, "CONTRIBUTOR"), "?x=1").document(400).errorCode())
        val response = request(token(user, "CONTRIBUTOR", "SPECIALIST")).document(200)
        val resource = response.getValue("data").jsonObject
        assertEquals("goals", resource.getValue("type").jsonPrimitive.content)
        assertEquals(user.toString(), resource.getValue("id").jsonPrimitive.content)
        val attributes = resource.getValue("attributes").jsonObject
        assertEquals(setOf("contributor", "specialist"), attributes.keys)
        assertEquals(5, attributes.getValue("specialist").jsonObject.getValue("words").jsonObject.getValue("target").jsonPrimitive.int)
        val meta = response.getValue("meta").jsonObject
        assertEquals("America/Mexico_City", meta.getValue("timeZone").jsonPrimitive.content)
        assertTrue(meta.getValue("date").jsonPrimitive.content.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
    }

    @Test
    fun adminSummaryReportsOnlyActiveCasesAtTheFixedClock() {
        val old = fixedNow.minusSeconds(4 * 86_400)
        val contributor = UUID.randomUUID()
        val specialist = UUID.randomUUID()
        val disabled = UUID.randomUUID()
        val recent = UUID.randomUUID()
        fun event(topic: String, type: String, id: UUID, at: Instant, payload: JsonObjectBuilder.() -> Unit) {
            val envelope = Envelope(UUID.randomUUID().toString(), type, 1, at.toString(), buildJsonObject(payload))
            events.accept(topic, id.toString(), Json.encodeToString(envelope))
        }
        fun profile(id: UUID, role: String, at: Instant, status: String = "ACTIVE") {
            event("identity.users", "UserRegistered", id, at) {
                put("userId", id.toString())
                putJsonArray("roles") { add(role) }
                put("status", status)
                put("createdAt", at.toString())
            }
        }
        profile(contributor, "CONTRIBUTOR", old)
        profile(specialist, "SPECIALIST", old)
        profile(disabled, "CONTRIBUTOR", old, "DISABLED")
        profile(recent, "CONTRIBUTOR", fixedNow)
        val pending = UUID.randomUUID()
        event("recording.contributions", "ContributionAnnounced", pending, old) {
            put("id", pending.toString())
            put("contributorId", contributor.toString())
            put("kind", "WORD")
            put("createdAt", old.toString())
        }
        event("recording.contributions", "ContributionSubmitted", pending, old) {
            put("contributionId", pending.toString())
            put("submittedAt", old.toString())
        }
        fun request(token: String?): HttpResponse<String> = HttpClient.newHttpClient().use { client ->
            val builder = HttpRequest.newBuilder(URI.create("http://localhost:$port/api/v1/goals/admin-summary"))
                .header("Accept", JSON_API_MEDIA_TYPE)
            token?.let { builder.header("Authorization", "Bearer $it") }
            client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
        }
        fun HttpResponse<String>.document(status: Int): JsonObject {
            assertEquals(status, statusCode())
            assertEquals(JSON_API_MEDIA_TYPE, headers().firstValue("Content-Type").orElse("").substringBefore(';'))
            return Json.parseToJsonElement(body()).jsonObject
        }
        assertEquals("AUTHENTICATION_REQUIRED", request(null).document(401).getValue("errors").jsonArray
            .single().jsonObject.getValue("code").jsonPrimitive.content)
        assertEquals("INSUFFICIENT_ROLE", request(token(specialist, "SPECIALIST")).document(403)
            .getValue("errors").jsonArray.single().jsonObject.getValue("code").jsonPrimitive.content)
        val result = request(token(UUID.randomUUID(), "ADMIN")).document(200)
            .getValue("data").jsonObject.getValue("attributes").jsonObject
        assertEquals("2026-12-15", result.getValue("date").jsonPrimitive.content)
        // Other tests in this class share the database: look only at this test's users.
        val mine = setOf(contributor, specialist, disabled, recent).map(UUID::toString).toSet()
        fun JsonObject.listOfMine(name: String) = getValue(name).jsonArray
            .filter { it.jsonObject.getValue("userId").jsonPrimitive.content in mine }
        assertEquals(listOf(buildJsonObject { put("userId", contributor.toString()); put("daysSinceLast", 4) }),
            result.listOfMine("contributors"))
        assertEquals(listOf(buildJsonObject { put("userId", specialist.toString()); put("pendingCount", 1); put("oldestAgeHours", 96) }),
            result.listOfMine("specialists"))
        val totals = result.getValue("totals").jsonObject
        assertEquals(result.getValue("contributors").jsonArray.size, totals.getValue("contributors").jsonPrimitive.content.toInt())
        assertEquals(result.getValue("specialists").jsonArray.size, totals.getValue("specialists").jsonPrimitive.content.toInt())
    }

    @TestConfiguration(proxyBeanMethods = false)
    class SummaryClock {
        @Bean @Primary fun summaryClock(): Clock = Clock.fixed(fixedNow, ZoneOffset.UTC)
    }

    companion object {
        private val fixedNow = Instant.parse("2026-12-15T14:00:00Z")
        @Container @JvmField val postgres = PostgreSQLContainer("postgres:17-alpine")
        private val key = ECKeyGenerator(Curve.P_384).keyID("goals-fixture").generate()
        private val jwks = WireMockServer(WireMockConfiguration.options().dynamicPort())

        @JvmStatic @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            jwks.start()
            jwks.stubFor(get("/jwks").willReturn(okJson(JWKSet(key.toPublicJWK()).toString())))
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri") { "${jwks.baseUrl()}/jwks" }
        }

        @JvmStatic @AfterAll fun stopJwks() = jwks.stop()

        private fun token(user: UUID, vararg roles: String): String {
            val claims = JWTClaimsSet.Builder().subject(user.toString()).issuer("nahuatl-corpus").audience("nahuatl-corpus")
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).claim("roles", roles.toList()).build()
            return SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES384).keyID(key.keyID).build(), claims)
                .apply { sign(ECDSASigner(key)) }.serialize()
        }
    }
}
