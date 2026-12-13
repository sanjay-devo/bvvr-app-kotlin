package com.bvvr.icc.util

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileNames {
    /** Audio recordings. */
    const val EXTENSION = ".m4a"
    /** Video recordings (1.0.4). */
    const val VIDEO_EXTENSION = ".mp4"
    const val PATTERN = "dd-MM-yyyy_hh.mm.ss-a"
    private val ILLEGAL = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val KNOWN = listOf(EXTENSION, VIDEO_EXTENSION)

    /** e.g. 13-12-2026_05.16.59-PM */
    fun baseName(startTime: Long): String = SimpleDateFormat(PATTERN, Locale.US).format(Date(startTime))

    /** A file in [dir] named from [startTime] that never overwrites an existing file. */
    fun uniqueFile(dir: File, startTime: Long, extension: String = EXTENSION): File {
        val base = baseName(startTime)
        var file = File(dir, base + extension)
        var i = 1
        while (file.exists()) {
            file = File(dir, "$base ($i)$extension")
            i++
        }
        return file
    }

    /** Cleans a user-entered name; returns the name without extension, or null if nothing usable remains. */
    fun sanitize(input: String, extension: String = EXTENSION): String? {
        var name = input.trim()
        if (name.endsWith(extension, ignoreCase = true)) name = name.dropLast(extension.length)
        name = name.replace(ILLEGAL, "_").trim().trimStart('.')
        if (name.isEmpty()) return null
        return name.take(120)
    }

    fun displayName(fileName: String): String {
        val ext = KNOWN.firstOrNull { fileName.endsWith(it, ignoreCase = true) } ?: return fileName
        return fileName.dropLast(ext.length)
    }
}
