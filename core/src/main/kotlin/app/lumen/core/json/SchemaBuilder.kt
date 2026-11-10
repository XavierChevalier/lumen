package app.lumen.core.json

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Tiny DSL to declare JSON-schema tool inputs without boilerplate. */
class ObjectSchemaBuilder {
    private val properties = linkedMapOf<String, JsonObject>()
    private val required = mutableListOf<String>()

    fun string(name: String, description: String, required: Boolean = false) =
        property(name, required) {
            put("type", "string")
            put("description", description)
        }

    fun enum(name: String, description: String, values: List<String>, required: Boolean = false) =
        property(name, required) {
            put("type", "string")
            put("description", description)
            putJsonArray("enum") { values.forEach { add(it) } }
        }

    fun boolean(name: String, description: String, required: Boolean = false) =
        property(name, required) {
            put("type", "boolean")
            put("description", description)
        }

    fun integer(name: String, description: String, required: Boolean = false) =
        property(name, required) {
            put("type", "integer")
            put("description", description)
        }

    fun freeObject(name: String, description: String, required: Boolean = false) =
        property(name, required) {
            put("type", "object")
            put("description", description)
            put("additionalProperties", JsonPrimitive(true))
        }

    private fun property(
        name: String,
        isRequired: Boolean,
        block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) {
        properties[name] = buildJsonObject(block)
        if (isRequired) required += name
    }

    fun build(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { properties.forEach { (k, v) -> put(k, v) } }
        if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(it) } })
    }
}

fun objectSchema(block: ObjectSchemaBuilder.() -> Unit): JsonObject =
    ObjectSchemaBuilder().apply(block).build()
