package app.yourneeds.foliocue

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** EPUB locations and sentence groups keyed by the original overlay fragment ID. */
internal data class NarratedPage(val locations: Map<String, String>, val sentences: Map<String, String>) {
    fun writeTo(output: DataOutputStream) {
        output.writeInt(locations.size)
        for ((anchor, location) in locations) {
            output.writeUTF(anchor)
            output.writeUTF(location)
            output.writeUTF(sentences[anchor].orEmpty())
        }
    }

    companion object {
        fun readFrom(input: DataInputStream): NarratedPage {
            val count = input.readInt()
            require(count in 0..1_000_000) { "Invalid location count" }
            val locations = HashMap<String, String>()
            val sentences = HashMap<String, String>()
            repeat(count) {
                val anchor = input.readUTF()
                locations[anchor] = input.readUTF()
                val sentence = input.readUTF()
                if (sentence.isNotEmpty()) sentences[anchor] = sentence
            }
            return NarratedPage(locations, sentences)
        }
    }
}

/** Chapter text can stay identical while an edited overlay selects different fragments. */
internal fun narrationAnchorSignature(anchors: Iterable<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (anchor in anchors) {
        digest.update(anchor.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte()) // NUL cannot occur in an XML ID.
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
