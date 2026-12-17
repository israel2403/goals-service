package mx.edu.orizaba.nahuatlcorpus.goals.api

import jakarta.servlet.http.HttpServletRequest
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mx.edu.orizaba.nahuatlcorpus.goals.application.ReadGoals
import mx.edu.orizaba.nahuatlcorpus.goals.domain.Counts
import mx.edu.orizaba.nahuatlcorpus.goals.domain.Role
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.ErrorCode
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.JsonApiDocument
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.JsonApiJson
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.ResourceObject
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class GoalsController(private val goals: ReadGoals) {
    @GetMapping("/api/v1/goals/me")
    fun me(@AuthenticationPrincipal jwt: Jwt, request: HttpServletRequest): ResponseEntity<String> {
        request.accepts()
        request.query()
        val progress = goals.me(UUID.fromString(jwt.subject)) ?: reject(ErrorCode.INSUFFICIENT_ROLE)
        val claims = (jwt.claims["roles"] as? List<*>).orEmpty()
        val roles = progress.profile.roles.filter { it.name in claims }
        if (Role.CONTRIBUTOR !in roles && Role.SPECIALIST !in roles) reject(ErrorCode.INSUFFICIENT_ROLE)
        val data = ResourceObject("goals", progress.profile.id.toString(), buildJsonObject {
            if (Role.CONTRIBUTOR in roles) put("contributor", progress.contributions.json(progress.target))
            if (Role.SPECIALIST in roles) put("specialist", progress.validations.json(progress.target))
        })
        val meta = buildJsonObject {
            put("date", progress.date.toString())
            put("timeZone", progress.profile.zone.id)
        }
        val body = JsonApiDocument(data = JsonApiJson.encodeToJsonElement(data), meta = meta)
        return ResponseEntity.ok().contentType(jsonApiMedia).header("Cache-Control", "no-store").header("Vary", "Accept")
            .body(JsonApiJson.encodeToString(body))
    }

    private fun Counts.json(target: Counts) = buildJsonObject {
        putJsonObject("words") { put("done", words); put("target", target.words) }
        putJsonObject("phrases") { put("done", phrases); put("target", target.phrases) }
    }
}
