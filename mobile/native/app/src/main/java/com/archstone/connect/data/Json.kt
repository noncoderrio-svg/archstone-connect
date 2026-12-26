package com.archstone.connect.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** One JSON setup for the whole app: the server adds fields over time, so unknown keys are fine. */
val CrmJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * SQLite rows send booleans as 0/1 (do_not_contact, must_change_password, ...); newer code sends true/false.
 * Both read as a Boolean here. "1", "true", any non-zero number = true; null = false.
 */
object FlexBool : KSerializer<Boolean> {
    override val descriptor = PrimitiveSerialDescriptor("FlexBool", PrimitiveKind.BOOLEAN)
    override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)
    override fun deserialize(decoder: Decoder): Boolean {
        if (decoder !is JsonDecoder) return decoder.decodeBoolean()
        val el = decoder.decodeJsonElement()
        if (el is JsonNull || el !is JsonPrimitive) return false
        el.booleanOrNull?.let { return it }
        el.doubleOrNull?.let { return it != 0.0 }
        return el.content.equals("true", ignoreCase = true) || el.content == "1"
    }
}
