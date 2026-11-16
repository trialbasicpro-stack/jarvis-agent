package com.fahim.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Minimal Gemini REST client: generateContent with one user turn made of a
 * text part and an optional JPEG screenshot part. Uses only JDK +
 * org.json, so the APK stays dependency-light.
 */
object GeminiClient {

    const val DEFAULT_MODEL = "gemini-2.5-flash"

    data class Result(val ok: Boolean, val text: String, val error: String, val retryable: Boolean)

    fun generate(apiKey: String, model: String, systemPrompt: String, userText: String, jpegB64: String?): Result {
        return try {
            val safeModel = if (model.isBlank()) DEFAULT_MODEL else model.trim()
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent"
            )
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", apiKey)

            val parts = JSONArray()
            parts.put(JSONObject().put("text", userText))
            if (!jpegB64.isNullOrBlank()) {
                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject().put("mime_type", "image/jpeg").put("data", jpegB64)
                    )
                )
            }
            val body = JSONObject()
            body.put(
                "contents",
                JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
            )
            body.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            body.put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.3)
                    .put("maxOutputTokens", 700)
                    .put("responseMimeType", "application/json")
            )

            val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }

            val code = conn.responseCode
            if (code in 200..299) {
                val text = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
                    .use { it.readText() }
                Result(true, extractText(text), "", false)
            } else {
                val err = try {
                    BufferedReader(InputStreamReader(conn.errorStream, StandardCharsets.UTF_8))
                        .use { it.readText() }
                } catch (_: Throwable) {
                    "http $code"
                }
                val msg = try {
                    JSONObject(err).optJSONObject("error")?.optString("message").orEmpty()
                } catch (_: Throwable) {
                    err.take(200)
                }
                val retryable = code >= 500 || code == 429
                Result(false, "", "HTTP $code: ${msg.take(220)}", retryable)
            }
        } catch (t: Throwable) {
            Result(false, "", t.message ?: t.javaClass.simpleName, true)
        }
    }

    /** Pull the concatenated text of the first candidate. */
    private fun extractText(raw: String): String {
        return try {
            val root = JSONObject(raw)
            val cands = root.optJSONArray("candidates")
            if (cands != null && cands.length() > 0) {
                val content = cands.getJSONObject(0).optJSONObject("content")
                val parts = content?.optJSONArray("parts")
                val sb = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val t = parts.getJSONObject(i).optString("text")
                        if (t.isNotEmpty()) sb.append(t)
                    }
                }
                sb.toString()
            } else ""
        } catch (t: Throwable) {
            raw
        }
    }

    /**
     * Models sometimes wrap JSON in ``` fences or prose; find the first
     * balanced {...} object and parse it.
     */
    fun parseAction(text: String): JSONObject? {
        if (text.isBlank()) return null
        val cleaned = text.replace("```json", "```").replace("```", "").trim()
        val start = cleaned.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until cleaned.length) {
            val c = cleaned[i]
            if (esc) {
                esc = false
                continue
            }
            when {
                c == '\\' && inStr -> esc = true
                c == '"' -> inStr = !inStr
                !inStr && c == '{' -> depth++
                !inStr && c == '}' -> {
                    depth--
                    if (depth == 0) {
                        return try {
                            JSONObject(cleaned.substring(start, i + 1))
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }
        }
        return null
    }
}
