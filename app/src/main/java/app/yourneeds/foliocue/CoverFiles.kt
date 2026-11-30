package app.yourneeds.foliocue

import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal class CoverFiles(private val disk: File) {
    suspend fun <T : Any> load(key: String, sources: List<() -> InputStream?>, decode: (File) -> T?,
                               onPrimary: (T) -> Unit = {}, compact: (T) -> ByteArray?): T? {
        val file = if (key.startsWith("versioned:")) File(disk, keyOf(key) + ".cover") else null
        if (file != null && file.isFile) {
            runCatching { decode(file) }.getOrNull()?.let { saved ->
                if (System.currentTimeMillis() - file.lastModified() >= 86_400_000) file.setLastModified(System.currentTimeMillis())
                onPrimary(saved)
                return saved
            }
        }
        for ((index, source) in sources.withIndex()) {
            val temporary = readSource(source) ?: continue
            try {
                val image = runCatching { decode(temporary) }.getOrNull() ?: continue
                if (index == 0) {
                    if (file != null) runCatching {
                        if (temporary.length() > 2 * 1024 * 1024) compact(image)?.let(temporary::writeBytes)
                        if (temporary.renameTo(file)) trimDisk()
                    }
                    onPrimary(image)
                }
                return image
            } finally { temporary.delete() }
        }
        return null
    }

    private suspend fun readSource(source: () -> InputStream?): File? {
        repeat(2) { attempt ->
            try {
                return source()?.use(::readCover)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                val temporary = failure is IOException || (failure is OrbitHttp && (failure.status == 408 || failure.status in 500..599))
                if (attempt > 0 || !temporary) return null
                delay(500)
            }
        }
        return null
    }

    private fun readCover(stream: InputStream): File? {
        disk.mkdirs()
        val temporary = File.createTempFile("cover-", ".tmp", disk)
        var complete = false
        try {
            temporary.outputStream().use { out ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > 24L * 1024 * 1024) return null
                    out.write(buffer, 0, count)
                }
            }
            complete = true
            return temporary
        } finally {
            if (!complete) temporary.delete()
        }
    }

    private var writes = 0

    @Synchronized private fun trimDisk() {
        if (writes++ % 8 != 0) return
        val covers = disk.listFiles { file -> file.extension == "cover" }.orEmpty()
        var size = covers.sumOf(File::length)
        if (size <= 64L * 1024 * 1024) return
        for (file in covers.sortedBy(File::lastModified)) {
            val length = file.length()
            if (file.delete()) size -= length
            if (size <= 48L * 1024 * 1024) break
        }
    }
}
