package app.prosensor.core.capture

/**
 * Matches RAW images with their capture metadata by sensor timestamp. The two arrive in either
 * order, and a DNG file needs both. Unmatched images are released, because the camera stalls when
 * too many of its buffers are held.
 */
class FramePairer<I : Any, M : Any>(
    private val capacity: Int,
    private val release: (I) -> Unit,
    private val onPair: (I, M) -> Unit,
) {
    private val images = LinkedHashMap<Long, I>()
    private val metadata = LinkedHashMap<Long, M>()

    fun addImage(timestamp: Long, image: I) {
        val m = metadata.remove(timestamp)
        if (m != null) onPair(image, m)
        else {
            images.put(timestamp, image)?.let(release)
            while (images.size > capacity) images.remove(images.keys.first())?.let(release)
        }
    }

    fun addMetadata(timestamp: Long, m: M) {
        val image = images.remove(timestamp)
        if (image != null) onPair(image, m)
        else {
            metadata[timestamp] = m
            while (metadata.size > capacity) metadata.remove(metadata.keys.first())
        }
    }

    fun clear() {
        images.values.forEach(release)
        images.clear(); metadata.clear()
    }
}
