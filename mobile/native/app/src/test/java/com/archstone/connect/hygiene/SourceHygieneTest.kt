package com.archstone.connect.hygiene

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source checks that keep whole classes of review findings from coming back:
 * - mojibake (UTF-8 text decoded as Windows-1252 and saved again, e.g. "â€¦" for "…", "Â·" for "·");
 * - BOMs and CRLF line endings;
 * - the session cookie being handed to the system DownloadManager;
 * - customer files written straight into the shared Downloads folder.
 */
class SourceHygieneTest {

    private val root: File get() = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun sources(): List<File> = root.walkTopDown()
        .filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
        .toList()

    @Test fun no_mojibake_in_kotlin_or_xml() {
        // Built from code points so this test file itself stays clean.
        val bad = listOf("\u00e2\u20ac", "\u00c2", "\u00c3\u00a2")
        val hits = sources().flatMap { f ->
            f.readLines(Charsets.UTF_8).mapIndexedNotNull { i, line ->
                if (bad.any { line.contains(it) }) "${f.path}:${i + 1}" else null
            }
        }
        assertTrue("Garbled characters (re-save as UTF-8): $hits", hits.isEmpty())
    }

    @Test fun no_bom_and_no_crlf() {
        val hits = sources().filter { f ->
            val b = f.readBytes()
            (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) ||
                b.indexOf('\r'.code.toByte()) >= 0
        }.map { it.path }
        assertTrue("BOM or CRLF in: $hits", hits.isEmpty())
    }

    @Test fun session_cookie_never_goes_to_download_manager() {
        val hits = sources().filter { it.extension == "kt" }.filter { f ->
            val t = f.readText()
            t.contains("DownloadManager.Request") && Regex("addRequestHeader\\(\\s*\"Cookie\"").containsMatchIn(t)
        }.map { it.path }
        assertTrue("Cookie header given to DownloadManager in: $hits", hits.isEmpty())
    }

    @Test fun customer_files_never_inserted_into_shared_downloads() {
        // MobileAppTab downloads the PUBLIC app installer (no sign-in, no customer data), so it may use Downloads.
        val hits = sources().filter { it.extension == "kt" && it.name != "MobileAppTab.kt" }.filter { f ->
            val t = f.readText()
            t.contains("MediaStore.Downloads.EXTERNAL_CONTENT_URI") || t.contains("setDestinationInExternalPublicDir")
        }.map { it.path }
        assertTrue("Shared Downloads writes in: $hits", hits.isEmpty())
    }
}
