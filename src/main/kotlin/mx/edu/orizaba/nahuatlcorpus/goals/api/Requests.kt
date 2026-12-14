package mx.edu.orizaba.nahuatlcorpus.goals.api

import jakarta.servlet.http.HttpServletRequest
import java.util.Collections
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.*
import org.springframework.http.MediaType

internal val jsonApiMedia = MediaType.parseMediaType(JSON_API_MEDIA_TYPE)
internal fun HttpServletRequest.accepts(target: MediaType = jsonApiMedia) {
    val header = Collections.list(getHeaders("Accept")).joinToString(",")
    if (header.isBlank()) return
    val ranges = try {
        MediaType.parseMediaTypes(header)
    } catch (_: IllegalArgumentException) {
        reject(ErrorCode.NOT_ACCEPTABLE)
    }
    val candidates = ranges.filter {
        it.includes(target) && it.parameters.keys.all { param -> param == "q" || (target == jsonApiMedia && param == "profile") }
    }
    if (target == jsonApiMedia && ranges.any { it.type == target.type && it.subtype == target.subtype } &&
        candidates.none { it.type == target.type && it.subtype == target.subtype }
    ) reject(ErrorCode.NOT_ACCEPTABLE)
    val preferred = candidates.maxWithOrNull(compareBy<MediaType> {
        if (it.isWildcardType) 0 else if (it.subtype == "*") 1 else if (it.isWildcardSubtype) 2 else 3
    }.thenBy { it.qualityValue })
    if (preferred == null || preferred.qualityValue <= 0) reject(ErrorCode.NOT_ACCEPTABLE)
}

internal fun HttpServletRequest.requireBodyType(expected: MediaType) {
    val type = try {
        MediaType.parseMediaType(contentType.orEmpty())
    } catch (_: IllegalArgumentException) {
        reject(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
    }
    if (type.type != expected.type || type.subtype != expected.subtype ||
        type.parameters.keys.any { it != "profile" || expected != jsonApiMedia }
    ) reject(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
}

internal fun HttpServletRequest.query(vararg allowed: String) {
    parameterMap.entries.forEach { (name, values) ->
        val safe = name.takeIf { it.matches(Regex("[a-zA-Z0-9_.\\[\\]-]{1,64}")) }
        if (name !in allowed) reject(ErrorCode.UNSUPPORTED_QUERY_PARAMETER, ErrorSource(parameter = safe))
        if (values.size != 1) reject(ErrorCode.INVALID_VALUE, ErrorSource(parameter = safe))
    }
}

private fun badParameter(name: String): Nothing = reject(ErrorCode.INVALID_VALUE, ErrorSource(parameter = name))
