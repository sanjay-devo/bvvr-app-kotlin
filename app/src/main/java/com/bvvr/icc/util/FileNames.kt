package com.bvvr.icc.util

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileNames {
    const val EXTENSION = ".m4a"
    const val PATTERN = "dd-MM-yyyy_hh.mm.ss-a"
    private val ILLEGAL = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    /** e.g. 13-12-2026_05.16.59-PM */
    fun baseName(startTime: Long): String = SimpleDateFormat(PATTERN, Locale.US).format(Date(startTime))

    /** A file in [dir] named from [startTime] that never overwrites an existing file. */
    fun uniqueFile(dir: File, startTime: Long): File {
        val base = baseName(startTime)
        var file = File(dir, base + EXTENSION)
        var i = 1
        while (file.exists()) {
            file = File(dir, "$base ($i)$EXTENSION")
            i++
        }
        return file
    }

    /** Cleans a user-entered name; returns the name without extension, or null if nothing usable remains. */
    fun sanitize(input: String): String? {
        var name = input.trim()
        if (name.endsWith(EXTENSION, ignoreCase = true)) name = name.dropLast(EXTENSION.length)
        name = name.replace(ILLEGAL, "_").trim().trimStart('.')
        if (name.isEmpty()) return null
        return name.take(120)
    }

    fun displayName(fileName: String): String =
        if (fileName.endsWith(EXTENSION, ignoreCase = true)) fileName.dropLast(EXTENSION.length) else fileName
}
