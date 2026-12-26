package com.archstone.connect.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Request bodies that must carry an explicit `null`. CrmJson has `explicitNulls = false`, which DROPS null fields, so a
 * body like `{ "manager_id": null }` would leave as `{}`. The server's `z.number().nullable()` (no default) then
 * refuses it with a 400, and `if (b.manager_id !== undefined)` silently keeps the old value. A serializer built on this
 * class writes its JsonObject as given, nulls included. Encode-only: these bodies are never read back.
 */
abstract class ExplicitNullWriter<T>(private val write: (T) -> JsonObject) : KSerializer<T> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor
    override fun serialize(encoder: Encoder, value: T) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        json.encodeJsonElement(write(value))
    }
    override fun deserialize(decoder: Decoder): T = throw SerializationException("Request body only")
}

/** A nullable id as a JSON value: the number, or an explicit JSON null. */
fun idOrNull(id: Long?): JsonElement = id?.let { JsonPrimitive(it) } ?: JsonNull
