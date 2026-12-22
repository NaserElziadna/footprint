package io.github.naserelziadna.footprint.core.engines

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder

/** Lenient accessors: the upstream databases are hand-edited, so a wrong type reads as "missing". */
internal fun JsonElement.prop(name: String): JsonElement? = (this as? JsonObject)?.get(name)

/**
 * Parses a document, or returns null when it is not JSON. kotlinx.serialization reads an unquoted word such as
 * "<html>" as a value, which must not pass for JSON here.
 */
internal fun parseOrNull(text: String): JsonElement? {
    val root = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        return null
    }
    val isWord = root is JsonPrimitive && !root.isString && root.content !in setOf("true", "false", "null") && root.content.toDoubleOrNull() == null
    return root.takeUnless { isWord }
}

internal fun JsonElement?.isString() = this is JsonPrimitive && isString

internal fun JsonElement.str(name: String): String? = (prop(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement.int(name: String): Int? = (prop(name) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toIntOrNull()

internal fun JsonElement?.isTrue() = this is JsonPrimitive && !isString && content == "true"

internal fun JsonElement?.isFalse() = this is JsonPrimitive && !isString && content == "false"

internal fun JsonElement.bool(name: String): Boolean {
    val v = prop(name)
    return v.isTrue() || v is JsonPrimitive && v.isString && (v.content == "true" || v.content == "True")
}

/** Reads a value that may be a single string/number or an array of them. */
internal fun JsonElement.strList(name: String): List<String> {
    val v = prop(name)
    return (if (v is JsonArray) v else listOfNotNull(v))
        .filterIsInstance<JsonPrimitive>()
        .filter { it.isString || it.content.first().let { c -> c == '-' || c.isDigit() } }
        .map { it.content }
}

internal fun JsonElement.intList(name: String): List<Int> = strList(name).mapNotNull { it.toIntOrNull() }

/** String pairs of an object, compared case-insensitively like HTTP headers; null when it is not an object. */
internal fun JsonElement.strDict(name: String): Map<String, String>? {
    val v = prop(name) as? JsonObject ?: return null
    val map = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
    for ((k, x) in v) map[k] = if (x is JsonPrimitive) x.content else x.toString()
    return map
}

/** Copies JSON replacing [token] inside every string value. */
internal fun JsonElement.replacing(token: String, value: String): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { it.value.replacing(token, value) })
    is JsonArray -> JsonArray(map { it.replacing(token, value) })
    is JsonPrimitive -> if (isString) JsonPrimitive(content.replace(token, value)) else this
}

/** RFC 3986 percent-encoding. */
internal fun percentEncode(s: String): String =
    URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

/** The host of a URL without "www.", used as a site name; null when it cannot be parsed. */
internal fun siteHost(url: String): String? = url.toHttpUrlOrNull()?.host?.replace("www.", "")
