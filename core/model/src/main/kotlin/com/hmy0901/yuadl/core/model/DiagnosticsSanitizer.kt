package com.hmy0901.yuadl.core.model

/**
 * Redacts cookies, tokens, GitHub PATs, signed URL query parameters, and private device paths
 * before diagnostic reports are copied or exported by the user.
 */
object DiagnosticsSanitizer {
    private val patRegex = Regex("""(ghp_[A-Za-z0-9_]{10,}|github_pat_[A-Za-z0-9_]{10,}|Bearer\s+[A-Za-z0-9._\-]{8,})""", RegexOption.IGNORE_CASE)
    private val headerSecretRegex = Regex("""(?i)(Cookie|Authorization|Set-Cookie|X-Auth-Token)\s*[:=]\s*[^\r\n]+""")
    private val signedUrlRegex = Regex("""(https?://[^\s?"'<>]+)\?([^\s"'<>]+)""")
    private val privateAppPathRegex = Regex("""/data/(?:user/\d+|data)/com\.hmy0901\.yuadl""")
    private val extStoragePathRegex = Regex("""/storage/emulated/\d+""")
    private val homePathRegex = Regex("""/home/[^/\s]+""")

    fun sanitize(raw: String): String {
        var out = raw
        out = patRegex.replace(out, "<REDACTED_TOKEN>")
        out = headerSecretRegex.replace(out) { m -> "${m.groupValues[1]}: <REDACTED>" }
        out = signedUrlRegex.replace(out) { m -> "${m.groupValues[1]}?<REDACTED_QUERY>" }
        out = privateAppPathRegex.replace(out, "<app_private_dir>")
        out = extStoragePathRegex.replace(out, "<external_storage>")
        out = homePathRegex.replace(out, "<user_home>")
        return out
    }

    fun sanitizeUrl(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val qIdx = url.indexOf('?')
        return if (qIdx >= 0) "${url.substring(0, qIdx)}?<REDACTED_QUERY>" else url
    }
}
