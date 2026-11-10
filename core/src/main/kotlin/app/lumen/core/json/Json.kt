package app.lumen.core.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

val LenientJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
}

class ToolInputException(message: String) : IllegalArgumentException(message)

fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

fun JsonObject.requireString(key: String): String =
    stringOrNull(key) ?: throw ToolInputException("Missing required parameter '$key'")

fun JsonObject.booleanOr(key: String, default: Boolean): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

fun JsonObject.intOr(key: String, default: Int): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: default

fun JsonObject.objectOrNull(key: String): JsonObject? = this[key] as? JsonObject

fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

fun JsonElement?.asArrayOrEmpty(): JsonArray = this as? JsonArray ?: JsonArray(emptyList())

fun JsonElement?.stringValue(): String? =
    when (this) {
        null, JsonNull -> null
        is JsonPrimitive -> contentOrNull
        else -> null
    }

fun parseObject(text: String): JsonObject =
    if (text.isBlank()) JsonObject(emptyMap()) else LenientJson.parseToJsonElement(text).jsonObject
