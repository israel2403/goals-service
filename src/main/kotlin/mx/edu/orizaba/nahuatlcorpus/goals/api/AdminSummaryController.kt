package mx.edu.orizaba.nahuatlcorpus.goals.api

import jakarta.servlet.http.HttpServletRequest
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import mx.edu.orizaba.nahuatlcorpus.goals.application.ReadAdminSummary
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.JsonApiDocument
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.JsonApiJson
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.ResourceObject
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class AdminSummaryController(private val summary: ReadAdminSummary) {
    @GetMapping("/api/v1/goals/admin-summary")
    fun summary(request: HttpServletRequest): ResponseEntity<String> {
        request.accepts()
        request.query()
        val result = summary.read()
        val data = ResourceObject("goals-admin-summary", result.date, JsonApiJson.encodeToJsonElement(result).jsonObject)
        return ResponseEntity.ok().contentType(jsonApiMedia).header("Cache-Control", "no-store").header("Vary", "Accept")
            .body(JsonApiJson.encodeToString(JsonApiDocument(data = JsonApiJson.encodeToJsonElement(data))))
    }
}
