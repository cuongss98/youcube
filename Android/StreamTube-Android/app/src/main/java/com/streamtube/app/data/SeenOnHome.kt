package com.streamtube.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.pow

/**
 * Which videos Home has put on screen lately and how often, so the ones the user keeps scrolling
 * past make room for others. Kept in one small file on the device for a week.
 */
class SeenOnHome(private val file: File?, private val scope: CoroutineScope) {
    private class Seen(val times: Int, val at: Long)

    private val writing = Mutex()
    private var save: Job? = null
    private val seen: LinkedHashMap<String, Seen> by lazy {
        val out = LinkedHashMap<String, Seen>()
        runCatching {
            val oldest = System.currentTimeMillis() - KEEP_MS
            file?.takeIf { it.exists() }?.forEachLine { line ->
                val (id, times, at) = line.split(' ')
                if (at.toLong() > oldest) out[id] = Seen(times.toInt(), at.toLong())
            }
        }
        out
    }

    /** 0 = not seen lately; grows with each time it was shown, up to 3, and fades over a few days. */
    @Synchronized fun weight(id: String, now: Long = System.currentTimeMillis()): Double {
        val s = seen[id] ?: return 0.0
        return s.times.coerceAtMost(3) * 0.5.pow((now - s.at).coerceAtLeast(0) / (2 * 86_400_000.0))
    }

    @Synchronized fun add(ids: Collection<String>, now: Long = System.currentTimeMillis()) {
        if (ids.isEmpty()) return
        for (id in ids) seen.remove(id).let { seen[id] = Seen((it?.times ?: 0) + 1, now) }
        while (seen.size > MAX) seen.remove(seen.keys.first())
        saveSoon()
    }

    @Synchronized fun clear() { seen.clear(); saveSoon() }

    private fun saveSoon() {
        if (file == null) return
        save?.cancel()
        save = scope.launch(Dispatchers.IO) {
            delay(2_000)
            val text = synchronized(this@SeenOnHome) { seen.entries.joinToString("\n") { "${it.key} ${it.value.times} ${it.value.at}" } }
            writing.withLock { runCatching { if (text.isEmpty()) file.delete() else file.writeText(text) } }
        }
    }

    private companion object {
        const val MAX = 800
        const val KEEP_MS = 7 * 86_400_000L
    }
}
