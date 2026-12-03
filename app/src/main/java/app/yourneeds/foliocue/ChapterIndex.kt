package app.yourneeds.foliocue

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream
import java.util.zip.ZipFile

/** Rebuildable sidecars in the edition's private profile folder. The source EPUB stays untouched. */
internal class ChapterIndex(private val book: File, private val archive: Boolean) {
    private val prefix by lazy { prefix(book) }

    fun localRevision(path: String): String? {
        if (!archive) return null
        return ZipFile(book).use { zip ->
            zip.getEntry(path)?.let { "${it.size}:${it.crc}" }
        }
    }

    fun <T> get(kind: String, chapter: String, revision: String, decode: (DataInputStream) -> T,
                encode: (DataOutputStream, T) -> Unit, build: () -> T): T {
        val target = File(book.parentFile, prefix + keyOf("$kind\u0000$chapter") + ".idx")
        if (target.isFile && target.length() <= MAX_INDEX_BYTES) {
            try {
                target.inputStream().buffered().use { raw ->
                    val checked = CheckedInputStream(raw, CRC32())
                    val input = DataInputStream(checked)
                    if (input.readUTF() == revision) {
                        val result = decode(input)
                        val actual = checked.checksum.value
                        if (input.readLong() == actual && input.read() == -1) return result
                    }
                }
            } catch (_: IOException) {
                // A truncated or obsolete index is a miss.
            } catch (_: IllegalArgumentException) {
                // Invalid counts or field values must never prevent opening the original.
            }
        }
        val result = build()
        try {
            val temp = File.createTempFile(prefix, ".tmp", target.parentFile)
            try {
                temp.outputStream().buffered().use { raw ->
                    val checked = CheckedOutputStream(raw, CRC32())
                    val out = DataOutputStream(checked)
                    out.writeUTF(revision)
                    encode(out, result)
                    out.writeLong(checked.checksum.value)
                }
                if (temp.length() <= MAX_INDEX_BYTES) {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally { temp.delete() }
        } catch (_: IOException) {
            // Read-only or full storage can still play the parsed chapter.
        }
        return result
    }

    companion object {
        private const val MAX_INDEX_BYTES = 128L * 1024 * 1024
        private fun prefix(book: File) = ".chapter-${keyOf(book.name)}-"
        fun remove(book: File) {
            val prefix = prefix(book)
            book.parentFile?.listFiles { _, name -> name.startsWith(prefix) && name.endsWith(".idx") }
                ?.forEach { it.delete() }
        }
    }
}

internal fun xmlDigest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

internal fun readChapterCues(input: DataInputStream): List<Cue> {
    val count = input.readInt()
    // Each row has two integer timestamps, a fragment flag and an audio-path flag.
    require(count in 0..1_000_000 && count <= input.available() / 10)
    var audio = ""
    return List(count) {
        if (input.readBoolean()) audio = input.readUTF()
        val fragment = if (input.readBoolean()) input.readUTF() else null
        val start = input.readInt()
        val end = input.readInt()
        require(audio.isNotEmpty() && start >= 0 && end > start)
        Cue(fragment, audio, start, end)
    }
}

internal fun writeChapterCues(out: DataOutputStream, cues: List<Cue>) {
    out.writeInt(cues.size)
    var lastAudio = ""
    for (cue in cues) {
        out.writeBoolean(lastAudio != cue.audio)
        if (lastAudio != cue.audio) {
            lastAudio = cue.audio
            out.writeUTF(lastAudio)
        }
        out.writeBoolean(cue.fragment != null)
        if (cue.fragment != null) out.writeUTF(cue.fragment)
        out.writeInt(cue.start)
        out.writeInt(cue.end)
    }
}
