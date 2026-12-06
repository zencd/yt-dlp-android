package com.pasza.ytdlp.ui

/**
 * Splits user input into candidate URLs.  A URL cannot contain whitespace, so
 * spaces, tabs and newlines all separate URLs.  Unicode space separators (for
 * example the non-breaking space copied from a web page) are handled too.
 */
fun splitUrlInput(input: String): List<String> =
    input.split(URL_SEPARATOR)
        .map { it.trim() }
        .filter { it.isNotEmpty() }

fun isHttpUrl(token: String): Boolean {
    val lower = token.lowercase()
    return lower.startsWith("http://") || lower.startsWith("https://")
}

private val URL_SEPARATOR = Regex("[\\s\\p{Zs}]+")
