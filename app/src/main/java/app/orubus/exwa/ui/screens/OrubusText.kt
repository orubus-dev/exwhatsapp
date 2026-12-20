package app.orubus.exwa.ui.screens

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import java.io.InputStream

// Text imports are editable drafts. Reject oversized or binary input instead
// of silently cutting off the end or uploading a file to the service.
internal fun importedPrompt(stream: InputStream, prefix: String): String {
    val buffer = ByteArray(16001)
    var size = 0
    while (size < buffer.size) {
        val n = stream.read(buffer, size, buffer.size-size)
        if (n < 0) break
        require(n > 0)
        size += n
    }
    require(size in 1..16000)
    val body = buffer.decodeToString(0, size, throwOnInvalidSequence = true).removePrefix("\uFEFF")
    require(body.isNotBlank() && '\u0000' !in body)
    return (if (prefix.isBlank()) body else "$prefix\n\n$body").also { require(it.length <= 4000) }
}

// Keep code literal. Never load remote images or launch links from model text.
internal fun orubusText(raw: String): AnnotatedString {
    if (raw.length > 32000) return AnnotatedString(raw)
    return buildAnnotatedString {
        var code = false
        raw.split('\n').forEachIndexed { index, line ->
            if (line.trimStart().startsWith("```")) {
                code = !code
                return@forEachIndexed
            }
            if (index > 0 && length > 0) append('\n')
            if (code) {
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace))
                append(line)
                pop()
            } else {
                val heading = line.takeWhile { it == '#' }.length
                val header = heading in 1..6 && line.getOrNull(heading) == ' '
                if (header) pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                val body = if (header) line.drop(heading+1) else if (line.startsWith("- ")) "• " + line.drop(2) else line
                append(styledText(body.replace("**", "*")))
                if (header) pop()
            }
        }
    }
}
