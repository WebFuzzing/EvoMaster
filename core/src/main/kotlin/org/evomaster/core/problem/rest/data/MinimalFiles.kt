package org.evomaster.core.problem.rest.data

import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_ANY
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_GIF
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_HTML
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_JPEG
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_JSON
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_OCTET_STREAM
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_PDF
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_PNG
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_SVG
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_WEBP
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_XML
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_ZIP
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Smallest valid file of each content type, to pass the checks APIs do on uploads (eg magic bytes, or decoding).
 * Each file is a Latin-1 String, ie one char per byte, as the multipart body is sent as ISO-8859-1.
 * Plain text and CSV are left to the search, as any string is valid.
 * TODO real Office files: docx, xlsx and pptx get the minimal ZIP (only extension and magic bytes checks pass),
 *  and legacy doc, xls and ppt get nothing
 */
object MinimalFiles {

    /**
     * Content type to file. PDF is ASCII only, the others need the multipart body to be sent as bytes.
     */
    val files: Map<String, String> by lazy {
        listOf(
            //1 empty page. The xref offsets are the byte positions of each "k 0 obj", and its lines end with a space
            CONTENT_TYPE_PDF to listOf(
                "%PDF-1.4",
                "1 0 obj", "<< /Type /Catalog /Pages 2 0 R >>", "endobj",
                "2 0 obj", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "endobj",
                "3 0 obj", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1 1] >>", "endobj",
                "xref", "0 4",
                "0000000000 65535 f ", "0000000009 00000 n ", "0000000058 00000 n ", "0000000115 00000 n ",
                "trailer", "<< /Size 4 /Root 1 0 R >>",
                "startxref", "182",
                "%%EOF"
            ).joinToString("\n", postfix = "\n"),
            //1x1 RGBA, transparent
            CONTENT_TYPE_PNG to fromHex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c4890000000b49444154789c6360000200000500017a5eab3f0000000049454e44ae426082"),
            //1x1 grayscale, optimized Huffman tables
            CONTENT_TYPE_JPEG to fromBase64("/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACP/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AP7//2Q=="),
            CONTENT_TYPE_GIF to fromHex("47494638396101000100800000ffffff00000021f90401000000002c00000000010001000002024401003b"),
            //1x1 lossless WebP
            CONTENT_TYPE_WEBP to fromBase64("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA=="),
            //empty archive, ie only the end of central directory record
            CONTENT_TYPE_ZIP to fromHex("504b0506" + "00".repeat(18)),
            CONTENT_TYPE_JSON to "{}",
            CONTENT_TYPE_XML to "<a/>",
            CONTENT_TYPE_SVG to "<svg xmlns=\"http://www.w3.org/2000/svg\"/>",
            CONTENT_TYPE_HTML to "<!DOCTYPE html><html></html>"
        ).toMap()
    }

    /**
     * Files matching the content types declared for a part (eg in its `encoding`).
     * Any type is accepted if nothing is declared, or for octet-stream and wildcards (eg image/{*}).
     */
    fun forContentTypes(declared: List<String>): List<String> {
        if (declared.isEmpty()) return files.values.toList()
        return declared.flatMap { d ->
            val t = normalize(d)
            when {
                t == CONTENT_TYPE_ANY || t == CONTENT_TYPE_OCTET_STREAM -> files.values
                t.endsWith("/*") -> files.filterKeys { it.startsWith(t.removeSuffix("*")) }.values
                else -> listOfNotNull(files[t])
            }
        }.distinct()
    }

    /**
     * Content type of [value] if it is one of the minimal files, null otherwise
     */
    fun contentTypeOf(value: String): String? = files.entries.firstOrNull { it.value == value }?.key

    /**
     * Same, but if the ZIP is used for an Office type in [declared], then that type
     */
    fun contentTypeOf(value: String, declared: List<String>): String? {
        val type = contentTypeOf(value)
        if (type != CONTENT_TYPE_ZIP) return type
        return declared.firstOrNull { normalize(it) == CONTENT_TYPE_ZIP }?.takeIf { isOfficeType(it) } ?: type
    }

    private fun isOfficeType(contentType: String) = contentType.contains("openxmlformats", ignoreCase = true)

    private fun normalize(contentType: String): String {
        val t = contentType.substringBefore(";").trim().lowercase()
        return when {
            t == "image/jpg" || t == "image/pjpeg" -> CONTENT_TYPE_JPEG
            t == "text/xml" -> CONTENT_TYPE_XML
            //Office files are zip archives
            t.contains("zip") || isOfficeType(t) -> CONTENT_TYPE_ZIP
            else -> t
        }
    }

    private fun fromBytes(bytes: ByteArray) = String(bytes, StandardCharsets.ISO_8859_1)

    private fun fromBase64(b64: String) = fromBytes(Base64.getDecoder().decode(b64))

    private fun fromHex(hex: String) = fromBytes(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
}
