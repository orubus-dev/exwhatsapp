package com.orubus.duckai

import org.json.JSONObject

/**
 * THE REALTIME VOICE WIRE — event shapes for duck.ai voice mode.
 *
 * Voice mode is a WebRTC session: an Opus audio track each way plus a
 * "duckai-voice-session" datachannel that speaks the OpenAI realtime
 * protocol. The server runs the VAD, the transcription and the turn
 * taking — the client just plays audio and reads events. This object is
 * the pure, JVM-testable half of that protocol: event parsing and the
 * /duckchat/v1/session payload builder. The Android/WebRTC half lives in
 * VoiceChat.
 */
object VoiceEvents {

    // event types exactly as they arrive on the datachannel
    const val SESSION_CREATED = "session.created"
    const val SPEECH_STARTED = "input_audio_buffer.speech_started"
    const val SPEECH_STOPPED = "input_audio_buffer.speech_stopped"
    const val BUFFER_COMMITTED = "input_audio_buffer.committed"
    const val USER_TRANSCRIPT_DELTA = "conversation.item.input_audio_transcription.delta"
    const val USER_TRANSCRIPT_DONE = "conversation.item.input_audio_transcription.completed"
    const val RESPONSE_CREATED = "response.created"
    const val RESPONSE_DONE = "response.done"
    const val OUTPUT_ITEM_ADDED = "response.output_item.added"
    const val OUTPUT_ITEM_DONE = "response.output_item.done"
    const val ASSISTANT_DELTA = "response.output_audio_transcript.delta"
    const val ASSISTANT_DONE = "response.output_audio_transcript.done"
    const val AUDIO_STARTED = "output_audio_buffer.started"
    const val AUDIO_STOPPED = "output_audio_buffer.stopped"
    const val AUDIO_CLEARED = "output_audio_buffer.cleared"
    const val ERROR = "error"

    /** Null-safe parse of one datachannel frame (JSON or bust). */
    fun parse(raw: String): JSONObject? = try {
        val j = JSONObject(raw)
        if (j.optString("type").isNotBlank()) j else null
    } catch (_: Exception) { null }

    /** The user's words so far, while they are still talking. */
    fun userTranscriptDelta(j: JSONObject): String? =
        if (j.optString("type") == USER_TRANSCRIPT_DELTA) j.optString("delta").takeIf { it.isNotEmpty() } else null

    /** The user's finished sentence. */
    fun userTranscriptDone(j: JSONObject): String? =
        if (j.optString("type") == USER_TRANSCRIPT_DONE) j.optString("transcript").takeIf { it.isNotBlank() } else null

    /** The assistant's words, streaming (accumulate the deltas). */
    fun assistantDelta(j: JSONObject): String? =
        if (j.optString("type") == ASSISTANT_DELTA) j.optString("delta").takeIf { it.isNotEmpty() } else null

    /** The assistant's finished turn (full sentence, or from the item). */
    fun assistantText(j: JSONObject): String? {
        if (j.optString("type") == ASSISTANT_DONE) {
            val t = j.optString("transcript")
            if (t.isNotBlank()) return t
        }
        if (j.optString("type") == OUTPUT_ITEM_DONE) {
            val item = j.optJSONObject("item") ?: return null
            if (item.optString("type") != "message") return null
            val content = item.optJSONArray("content") ?: return null
            for (i in 0 until content.length()) {
                val c = content.optJSONObject(i) ?: continue
                val t = c.optString("transcript")
                if (t.isNotBlank()) return t
            }
        }
        return null
    }

    /** True when the server started/finished hearing the human. */
    fun isSpeechStarted(j: JSONObject): Boolean = j.optString("type") == SPEECH_STARTED
    fun isSpeechStopped(j: JSONObject): Boolean = j.optString("type") == SPEECH_STOPPED

    /** True when the assistant's audio started/stopped (for UI glow). */
    fun isAudioStarted(j: JSONObject): Boolean = j.optString("type") == AUDIO_STARTED
    fun isAudioStopped(j: JSONObject): Boolean = j.optString("type") == AUDIO_STOPPED

    /** True when a full response finished (the turn is complete). */
    fun isResponseDone(j: JSONObject): Boolean = j.optString("type") == RESPONSE_DONE

    /** True when a response completed with a status that is not "completed". */
    fun responseFailed(j: JSONObject): Boolean {
        if (j.optString("type") != RESPONSE_DONE) return false
        val resp = j.optJSONObject("response") ?: return false
        val st = resp.optString("status")
        return st.isNotEmpty() && st != "completed"
    }

    /** The search tool mid-flight — the model is reaching for the web. */
    fun isWebSearch(j: JSONObject): Boolean {
        if (j.optString("type") != OUTPUT_ITEM_ADDED && j.optString("type") != OUTPUT_ITEM_DONE) return false
        val item = j.optJSONObject("item") ?: return false
        return item.optString("type") == "function_call" && item.optString("name") == "WebSearch"
    }

    /** A lane-level error frame: {type:"error", …} — surface to the human. */
    fun errorMessage(j: JSONObject): String? {
        if (j.optString("type") != ERROR) return null
        val err = j.optJSONObject("error")
        val code = err?.optString("code").takeUnless { it.isNullOrBlank() }
        val msg = err?.optString("message").takeUnless { it.isNullOrBlank() }
        return when {
            code != null && msg != null -> "$code: $msg"
            code != null -> code
            msg != null -> msg
            else -> "voice error"
        }
    }
}

/**
 * The /duckchat/v1/session payload — pure and testable. The offer SDP is
 * mandatory; the voice persona (`voice-1`..`voice-4`) and the chat context
 * ({model, messages, summary?}) are optional — on a 422 the lane retries
 * without them (the browser does exactly that).
 */
object VoiceWire {

    fun sessionPayload(offerSdp: String, voice: String?, context: JSONObject?): JSONObject {
        val body = JSONObject().put("sdp", offerSdp)
        if (!voice.isNullOrBlank() || context != null) {
            val session = JSONObject()
            if (!voice.isNullOrBlank()) session.put("voice", voice)
            if (context != null) session.put("context", context)
            body.put("session", session)
        }
        return body
    }

    /**
     * The voice continuation context: the model the chat was on, the
     * memory window as canonical messages, the soul summary when one
     * exists. Lets a voice call continue a typed conversation in place.
     */
    fun contextJson(model: String, messages: org.json.JSONArray, summary: String?): JSONObject {
        val ctx = JSONObject().put("model", model)
        if (summary != null && summary.isNotBlank()) ctx.put("summary", summary)
        ctx.put("messages", messages)
        return ctx
    }
}
