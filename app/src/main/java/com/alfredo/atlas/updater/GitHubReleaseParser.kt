package com.alfredo.atlas.updater

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val releaseNotes: String? = null
)

object GitHubReleaseParser {

    private val ALLOWED_HOSTS = listOf(
        "https://github.com/",
        "https://objects.githubusercontent.com/",
        "https://release-assets.githubusercontent.com/"
    )

    private val EXPANDED_APK_HREF_REGEX =
        Regex("""href="(/[^"]+/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)

    fun extractTagFromRedirectUrl(locationUrl: String?): String? {
        if (locationUrl.isNullOrBlank()) return null
        val marker = "/releases/tag/"
        val idx = locationUrl.indexOf(marker, ignoreCase = true)
        if (idx < 0) return null
        val tag = locationUrl.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        return tag.takeIf { it.isNotEmpty() }
    }

    fun parseExpandedAssetsHtml(tagName: String, html: String): GitHubReleaseInfo? {
        val normalizedVersion = normalizeVersion(tagName)
        if (normalizedVersion.isEmpty()) return null

        val match = EXPANDED_APK_HREF_REGEX.find(html) ?: return null
        val relativePath = match.groupValues[1].trim()
        val downloadUrl = "https://github.com$relativePath"
        if (!isTrustedDownloadUrl(downloadUrl)) return null

        val assetName = relativePath.substringAfterLast('/')
        if (!assetName.endsWith(".apk", ignoreCase = true)) return null

        return GitHubReleaseInfo(
            tagName = tagName.trim(),
            versionName = normalizedVersion,
            apkAssetName = assetName,
            apkDownloadUrl = downloadUrl,
            releaseNotes = null
        )
    }

    fun parseLatestRelease(json: String): GitHubReleaseInfo? {
        val tagName = extractTopLevelStringField(json, "tag_name")?.trim().orEmpty()
        if (tagName.isEmpty()) return null

        val normalizedVersion = normalizeVersion(tagName)
        if (normalizedVersion.isEmpty()) return null

        val releaseNotes = extractTopLevelStringField(json, "body")?.trim()
        val assetsArray = extractArrayByKey(json, "assets") ?: return null
        val assetObjects = splitJsonObjects(assetsArray)

        for (assetJson in assetObjects) {
            val name = extractTopLevelStringField(assetJson, "name")?.trim().orEmpty()
            val url = extractTopLevelStringField(assetJson, "browser_download_url")?.trim().orEmpty()
            if (name.endsWith(".apk", ignoreCase = true) && isTrustedDownloadUrl(url)) {
                return GitHubReleaseInfo(
                    tagName = tagName,
                    versionName = normalizedVersion,
                    apkAssetName = name,
                    apkDownloadUrl = url,
                    releaseNotes = releaseNotes?.takeIf { it.isNotBlank() }
                )
            }
        }
        return null
    }

    fun isRemoteVersionNewer(currentVersion: String, remoteVersion: String): Boolean {
        val currentParts = parseVersionParts(currentVersion)
        val remoteParts = parseVersionParts(remoteVersion)
        if (currentParts.isEmpty() || remoteParts.isEmpty()) return false

        val maxLen = maxOf(currentParts.size, remoteParts.size)
        for (i in 0 until maxLen) {
            val cur = currentParts.getOrElse(i) { 0 }
            val rem = remoteParts.getOrElse(i) { 0 }
            if (rem != cur) return rem > cur
        }
        return false
    }

    fun isValidRepositorySlug(slug: String): Boolean {
        return Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(slug.trim())
    }

    fun isTrustedDownloadUrl(url: String): Boolean {
        return ALLOWED_HOSTS.any { prefix -> url.startsWith(prefix, ignoreCase = true) }
    }

    fun normalizeVersion(raw: String): String {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
    }

    private fun parseVersionParts(version: String): List<Int> {
        val normalized = normalizeVersion(version)
        if (normalized.isEmpty()) return emptyList()
        return normalized.split('.').mapNotNull { it.toIntOrNull() }
    }

    private fun extractTopLevelStringField(json: String, key: String): String? {
        var i = 0
        var depth = 0
        var inString = false
        var escaped = false

        while (i < json.length) {
            val ch = json[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                i++
                continue
            }

            when (ch) {
                '{' -> {
                    depth++
                    i++
                }
                '}' -> {
                    depth--
                    i++
                }
                '[' -> {
                    depth++
                    i++
                }
                ']' -> {
                    depth--
                    i++
                }
                '"' -> {
                    if (depth == 1) {
                        val (parsedKey, afterKey) = readJsonString(json, i) ?: return null
                        var cursor = skipWhitespace(json, afterKey)
                        if (cursor < json.length && json[cursor] == ':') {
                            cursor = skipWhitespace(json, cursor + 1)
                            if (parsedKey == key) {
                                return if (cursor < json.length && json[cursor] == '"') {
                                    readJsonString(json, cursor)?.first
                                } else {
                                    null
                                }
                            }
                        }
                        i = afterKey
                    } else {
                        inString = true
                        i++
                    }
                }
                else -> i++
            }
        }
        return null
    }

    private fun extractArrayByKey(json: String, key: String): String? {
        var i = 0
        var depth = 0
        var inString = false
        var escaped = false

        while (i < json.length) {
            val ch = json[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                i++
                continue
            }

            when (ch) {
                '{', '[' -> {
                    depth++
                    i++
                }
                '}', ']' -> {
                    depth--
                    i++
                }
                '"' -> {
                    if (depth == 1) {
                        val (parsedKey, afterKey) = readJsonString(json, i) ?: return null
                        var cursor = skipWhitespace(json, afterKey)
                        if (cursor < json.length && json[cursor] == ':') {
                            cursor = skipWhitespace(json, cursor + 1)
                            if (parsedKey == key && cursor < json.length && json[cursor] == '[') {
                                val endIdx = findMatchingBracket(json, cursor, '[', ']') ?: return null
                                return json.substring(cursor, endIdx + 1)
                            }
                        }
                        i = afterKey
                    } else {
                        inString = true
                        i++
                    }
                }
                else -> i++
            }
        }
        return null
    }

    private fun splitJsonObjects(arrayJson: String): List<String> {
        val objects = mutableListOf<String>()
        var i = 0
        var inString = false
        var escaped = false

        while (i < arrayJson.length) {
            val ch = arrayJson[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                i++
                continue
            }
            when (ch) {
                '"' -> {
                    inString = true
                    i++
                }
                '{' -> {
                    val endIdx = findMatchingBracket(arrayJson, i, '{', '}') ?: break
                    objects.add(arrayJson.substring(i, endIdx + 1))
                    i = endIdx + 1
                }
                else -> i++
            }
        }
        return objects
    }

    private fun findMatchingBracket(text: String, start: Int, open: Char, close: Char): Int? {
        var depth = 0
        var inString = false
        var escaped = false

        for (i in start until text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return null
    }

    private fun readJsonString(text: String, start: Int): Pair<String, Int>? {
        if (start >= text.length || text[start] != '"') return null
        val sb = StringBuilder()
        var i = start + 1
        while (i < text.length) {
            val ch = text[i++]
            when {
                ch == '"' -> return sb.toString() to i
                ch == '\\' -> {
                    if (i >= text.length) return null
                    when (val esc = text[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > text.length) return null
                            val code = text.substring(i, i + 4).toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                }
                else -> sb.append(ch)
            }
        }
        return null
    }

    private fun skipWhitespace(text: String, start: Int): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }
}
