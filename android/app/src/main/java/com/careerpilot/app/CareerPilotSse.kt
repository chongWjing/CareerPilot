package com.careerpilot.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLEncoder

internal class SseLineParser(initialLastEventId: String? = null) {
    private var currentId: String? = null
    private var currentEvent: String? = null
    private val dataLines = mutableListOf<String>()
    var lastEventId: String? = initialLastEventId
        private set

    fun onLine(rawLine: String): SseFrame? {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) {
            return flush()
        }
        if (line.startsWith(':')) {
            return null
        }
        val colonIndex = line.indexOf(':')
        val field: String
        val value: String
        if (colonIndex == -1) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colonIndex)
            val afterColon = line.substring(colonIndex + 1)
            value = if (afterColon.startsWith(" ")) afterColon.substring(1) else afterColon
        }
        when (field) {
            "id" -> if ('\u0000' !in value) {
                currentId = value
                lastEventId = value
            }
            "event" -> currentEvent = value
            "data" -> dataLines += value
        }
        return null
    }

    fun finish(): SseFrame? = flush()

    private fun flush(): SseFrame? {
        val hadData = dataLines.isNotEmpty()
        val frame = if (hadData) {
            SseFrame(
                id = currentId,
                event = currentEvent?.takeIf { it.isNotBlank() } ?: "message",
                data = dataLines.joinToString("\n"),
            )
        } else {
            null
        }
        currentId = null
        currentEvent = null
        dataLines.clear()
        return frame
    }
}

internal fun encodeSegment(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun readHttpLine(input: InputStream): String? {
    val buffer = ByteArrayOutputStream()
    while (true) {
        val next = input.read()
        if (next == -1) {
            return if (buffer.size() == 0) null else buffer.toByteArray().toString(Charsets.US_ASCII)
        }
        if (next == '\n'.code) break
        if (next != '\r'.code) buffer.write(next)
    }
    return buffer.toByteArray().toString(Charsets.US_ASCII)
}

internal fun readExactBytes(input: InputStream, length: Int): ByteArray {
    if (length <= 0) return ByteArray(0)
    val result = ByteArray(length)
    var offset = 0
    while (offset < length) {
        val read = input.read(result, offset, length - offset)
        if (read == -1) break
        offset += read
    }
    return if (offset == length) result else result.copyOf(offset)
}

internal fun readChunkedBody(input: InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    while (true) {
        val sizeLine = readHttpLine(input) ?: break
        val sizeHex = sizeLine.substringBefore(';').trim()
        val chunkSize = sizeHex.toIntOrNull(16) ?: break
        if (chunkSize == 0) {
            while (true) {
                val trailer = readHttpLine(input)
                if (trailer.isNullOrEmpty()) break
            }
            break
        }
        val chunk = readExactBytes(input, chunkSize)
        out.write(chunk)
        readHttpLine(input)
    }
    return out.toByteArray()
}
