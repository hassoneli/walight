package com.netcompss.walight.web

import com.netcompss.walight.model.WaCallDirection
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.WaCallState
import com.netcompss.walight.model.WaChat
import com.netcompss.walight.model.WaMessage

/**
 * Zero-dependency JSON parser for payloads emitted by wa_bridge.js.
 * Works identically on Android runtime and plain JVM unit tests.
 */
object WaBridgeParser {

    fun parseChats(json: String): List<WaChat> {
        val items = parseObjectArray(json)
        return items.mapNotNull { obj ->
            val name = obj["name"]?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            WaChat(
                id = obj["id"]?.ifBlank { name } ?: name,
                name = name,
                lastMessage = obj["lastMessage"].orEmpty(),
                time = obj["time"].orEmpty(),
                unreadCount = obj["unreadCount"]?.toIntOrNull() ?: 0,
                isMuted = obj["isMuted"] == "true"
            )
        }
    }

    fun parseMessages(json: String): List<WaMessage> {
        val items = parseObjectArray(json)
        return items.mapIndexedNotNull { idx, obj ->
            val text = obj["text"].orEmpty()
            val hasImage = obj["hasImage"] == "true"
            val hasAudio = obj["hasAudio"] == "true"
            val audioSeconds = obj["audioSeconds"]?.toIntOrNull() ?: 0
            if (text.isBlank() && !hasImage && !hasAudio) return@mapIndexedNotNull null
            WaMessage(
                id = obj["id"]?.ifBlank { "msg_$idx" } ?: "msg_$idx",
                sender = obj["sender"].orEmpty(),
                text = text.ifBlank { if (hasAudio) "[Voice Message]" else "[Photo]" },
                time = obj["time"].orEmpty(),
                isOutgoing = obj["isOutgoing"] == "true",
                hasImage = hasImage,
                hasAudio = hasAudio,
                audioSeconds = audioSeconds
            )
        }
    }

    fun parseCallState(json: String): WaCallState {
        val obj = parseSingleObject(json)
        val phase = when (obj["state"]?.uppercase()) {
            "CALLING" -> WaCallPhase.CALLING
            "RINGING" -> WaCallPhase.RINGING
            "CONNECTING" -> WaCallPhase.CONNECTING
            "ACTIVE" -> WaCallPhase.ACTIVE
            "ENDED" -> WaCallPhase.ENDED
            else -> WaCallPhase.IDLE
        }
        val direction = when (obj["direction"]?.uppercase()) {
            "OUTGOING" -> WaCallDirection.OUTGOING
            "INCOMING" -> WaCallDirection.INCOMING
            else -> WaCallDirection.NONE
        }
        return WaCallState(
            seq = obj["seq"]?.toLongOrNull() ?: 0L,
            phase = phase,
            callId = obj["callId"].orEmpty(),
            peerJid = obj["peerJID"].orEmpty(),
            peerName = obj["peerName"].orEmpty(),
            direction = direction,
            isMuted = obj["isMuted"] == "true",
            isRemoteMuted = obj["isRemoteMuted"] == "true",
            isVideo = obj["isVideo"] == "true",
            error = obj["error"].orEmpty(),
            endReason = obj["endReason"].orEmpty(),
            startedAtMs = obj["startedAt"]?.toLongOrNull() ?: 0L,
            audioPort = obj["audioPort"]?.toIntOrNull() ?: 18736,
            sampleRate = obj["sampleRate"]?.toIntOrNull() ?: 16000,
            frameSamples = obj["frameSamples"]?.toIntOrNull() ?: 960
        )
    }

    fun parseSingleObject(json: String): Map<String, String> {
        val s = json.trim()
        if (!s.startsWith("{")) return emptyMap()
        return parseObject(s, 0).first
    }

    internal fun parseObjectArray(json: String): List<Map<String, String>> {
        val result = mutableListOf<Map<String, String>>()
        val s = json.trim()
        if (!s.startsWith("[")) return result

        var i = 1
        val n = s.length
        while (i < n) {
            i = skipWhitespace(s, i)
            if (i >= n || s[i] == ']') break
            if (s[i] == ',') {
                i++
                continue
            }
            if (s[i] == '{') {
                val (map, nextIndex) = parseObject(s, i)
                result.add(map)
                i = nextIndex
            } else {
                i++
            }
        }
        return result
    }

    private fun parseObject(s: String, start: Int): Pair<Map<String, String>, Int> {
        val map = mutableMapOf<String, String>()
        var i = start + 1
        val n = s.length
        while (i < n) {
            i = skipWhitespace(s, i)
            if (i >= n) break
            if (s[i] == '}') return map to (i + 1)
            if (s[i] == ',') {
                i++
                continue
            }
            if (s[i] != '"') {
                i++
                continue
            }
            val (key, afterKey) = parseString(s, i)
            i = skipWhitespace(s, afterKey)
            if (i < n && s[i] == ':') i++
            i = skipWhitespace(s, i)
            if (i >= n) break
            val (value, afterValue) = when (s[i]) {
                '"' -> parseString(s, i)
                else -> parseLiteral(s, i)
            }
            map[key] = value
            i = afterValue
        }
        return map to i
    }

    private fun parseString(s: String, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = start + 1
        val n = s.length
        while (i < n) {
            val c = s[i]
            if (c == '"') {
                return sb.toString() to (i + 1)
            }
            if (c == '\\' && i + 1 < n) {
                i++
                when (val esc = s[i]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 < n) {
                            val hex = s.substring(i + 1, i + 5)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(c)
            }
            i++
        }
        return sb.toString() to i
    }

    private fun parseLiteral(s: String, start: Int): Pair<String, Int> {
        var i = start
        val n = s.length
        while (i < n && s[i] != ',' && s[i] != '}' && !s[i].isWhitespace()) {
            i++
        }
        val raw = s.substring(start, i)
        return (if (raw == "null") "" else raw) to i
    }

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    fun escapeJsString(input: String): String {
        val sb = StringBuilder(input.length + 8)
        for (c in input) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
