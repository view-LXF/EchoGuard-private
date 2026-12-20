package com.echoguard.app.core.audio

/** Owns event snapshots. Every read checks the monotonic expiry, even between cleanup ticks. */
internal class AlertAudioCache(private val now: () -> Long) {
    private data class Clip(val start: Long, val raw: ShortArray, val enhanced: ShortArray) {
        fun wipe() {
            raw.fill(0)
            enhanced.fill(0)
        }
    }
    private val clips = LinkedHashMap<String, Clip>()

    @Synchronized
    fun put(id: String, raw: ShortArray, enhanced: ShortArray): String? {
        val time = now()
        prune(time)
        clips.remove(id)?.wipe()
        if (raw.isEmpty()) {
            enhanced.fill(0)
            return null
        }
        clips[id] = Clip(time, raw, enhanced)
        if (clips.size <= 5) return null
        val oldest = clips.keys.first()
        remove(oldest)
        return oldest
    }

    /** Revoke in-flight reads of one event without affecting unrelated calls. */
    @Synchronized
    fun remove(id: String) { clips.remove(id)?.wipe() }

    class Playback(val samples: ShortArray, val isCurrent: () -> Boolean)

    fun copy(id: String, enhanced: Boolean): ShortArray? = forPlayback(id, enhanced)?.samples

    @Synchronized
    fun forPlayback(id: String, enhanced: Boolean): Playback? {
        prune(now())
        val clip = clips[id] ?: return null
        val samples = if (enhanced && clip.enhanced.isNotEmpty()) clip.enhanced else clip.raw
        return Playback(samples.copyOf()) {
            synchronized(this) {
                prune(now())
                clips[id] === clip
            }
        }
    }

    @Synchronized
    fun available(): Set<String> {
        prune(now())
        return clips.keys.toSet()
    }

    @Synchronized
    fun clear() {
        clips.values.forEach { it.wipe() }
        clips.clear()
    }

    private fun prune(time: Long) {
        val iterator = clips.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (time - entry.start !in 0L until 15_000L) {
                entry.wipe()
                iterator.remove()
            }
        }
    }
}
