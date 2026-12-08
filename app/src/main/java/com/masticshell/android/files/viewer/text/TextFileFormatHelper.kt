/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import java.util.Locale

/**
 * Pure Kotlin helper resolving concise format badge labels (e.g. "JSON", "TXT", "MD", "XML")
 * and recognizing editable plain-text / source-code file extensions.
 */
object TextFileFormatHelper {

    private val EXTENSION_BADGES = mapOf(
        "txt" to "TXT",
        "text" to "TXT",
        "md" to "MD",
        "markdown" to "MD",
        "json" to "JSON",
        "jsonl" to "JSONL",
        "json5" to "JSON5",
        "xml" to "XML",
        "yaml" to "YAML",
        "yml" to "YAML",
        "html" to "HTML",
        "htm" to "HTML",
        "xhtml" to "XHTML",
        "css" to "CSS",
        "scss" to "SCSS",
        "less" to "LESS",
        "js" to "JS",
        "mjs" to "JS",
        "cjs" to "JS",
        "jsx" to "JSX",
        "ts" to "TS",
        "tsx" to "TSX",
        "kt" to "KT",
        "kts" to "KTS",
        "java" to "JAVA",
        "py" to "PY",
        "rb" to "RB",
        "php" to "PHP",
        "sh" to "SH",
        "bash" to "SH",
        "zsh" to "SH",
        "bat" to "BAT",
        "cmd" to "CMD",
        "ps1" to "PS1",
        "c" to "C",
        "h" to "H",
        "cpp" to "C++",
        "cc" to "C++",
        "cxx" to "C++",
        "hpp" to "H++",
        "cs" to "C#",
        "rs" to "RS",
        "go" to "GO",
        "swift" to "SWIFT",
        "dart" to "DART",
        "lua" to "LUA",
        "sql" to "SQL",
        "csv" to "CSV",
        "tsv" to "TSV",
        "log" to "LOG",
        "ini" to "INI",
        "cfg" to "CFG",
        "conf" to "CONF",
        "toml" to "TOML",
        "properties" to "PROP",
        "prop" to "PROP",
        "gradle" to "GRADLE",
        "env" to "ENV",
        "svg" to "SVG",
        "diff" to "DIFF",
        "patch" to "PATCH",
        "tex" to "TEX",
        "rst" to "RST",
        "nfo" to "NFO",
        "srt" to "SRT",
        "vtt" to "VTT",
        "ass" to "ASS",
        "m3u" to "M3U",
        "m3u8" to "M3U8",
        "ics" to "ICS",
        "vcf" to "VCF"
    )

    private val EXACT_NAME_BADGES = mapOf(
        "makefile" to "MAKE",
        "dockerfile" to "DOCKER",
        "cmakelists.txt" to "CMAKE",
        ".gitignore" to "GIT",
        ".gitattributes" to "GIT",
        ".editorconfig" to "CONF",
        ".env" to "ENV",
        ".bashrc" to "SH",
        ".zshrc" to "SH",
        ".profile" to "SH",
        "readme" to "TXT",
        "license" to "TXT",
        "changelog" to "TXT"
    )

    private val MIME_BADGES = mapOf(
        "application/json" to "JSON",
        "application/xml" to "XML",
        "text/xml" to "XML",
        "text/html" to "HTML",
        "text/css" to "CSS",
        "text/csv" to "CSV",
        "text/markdown" to "MD",
        "application/javascript" to "JS",
        "application/ecmascript" to "JS",
        "application/typescript" to "TS",
        "application/x-sh" to "SH",
        "application/x-shellscript" to "SH",
        "application/yaml" to "YAML",
        "text/yaml" to "YAML",
        "text/plain" to "TXT"
    )

    val DISCOVERABLE_EXTENSIONS: Set<String> = EXTENSION_BADGES.keys

    fun resolveBadgeLabel(fileName: String?, mimeType: String? = null): String {
        val trimmed = fileName?.trim().orEmpty()
        if (trimmed.isNotEmpty()) {
            val lower = trimmed.lowercase(Locale.ROOT)
            EXACT_NAME_BADGES[lower]?.let { return it }

            val dot = lower.lastIndexOf('.')
            if (dot in 1 until lower.lastIndex) {
                val ext = lower.substring(dot + 1)
                EXTENSION_BADGES[ext]?.let { return it }
                if (ext.length in 1..6 && ext.all { it.isLetterOrDigit() }) {
                    return ext.uppercase(Locale.ROOT)
                }
            }
            if (lower.startsWith(".") && lower.length in 2..7) {
                val hiddenExt = lower.substring(1)
                EXTENSION_BADGES[hiddenExt]?.let { return it }
            }
        }
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (!normalizedMime.isNullOrEmpty()) {
            MIME_BADGES[normalizedMime]?.let { return it }
        }
        return "TXT"
    }

    fun isEditableTextFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        if (lower in EXACT_NAME_BADGES) return true
        val dot = lower.lastIndexOf('.')
        if (dot in 1 until lower.lastIndex) {
            return lower.substring(dot + 1) in DISCOVERABLE_EXTENSIONS
        }
        return false
    }
}
