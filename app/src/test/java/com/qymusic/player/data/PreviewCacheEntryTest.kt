package com.qymusic.player.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewCacheEntryTest {
    private fun entry(cacheKey: String = "online:kg:hash|320k") = PreviewCacheEntry(
        url = "https://example.com/song.mp3?sign=expired",
        songId = "hash",
        sourceKey = "kg",
        title = "歌曲",
        artist = "歌手",
        album = "专辑",
        durationMs = 180_000L,
        addedAtMs = 0L,
        cacheKey = cacheKey,
        rawJson = """{"hash":"original","_types":{"flac":{"hash":"lossless"}}}""",
        coverUrl = "https://example.com/cover.jpg",
    )

    @Test
    fun savingOtherQualityKeepsOriginalSourceFields() {
        val entry = entry()
        val song = entry.toSong()
        assertEquals(entry.rawJson, song.rawJson)
        assertEquals(entry.coverUrl, song.coverUrl)
        assertEquals(entry.songId, song.id)
        assertEquals(entry.sourceKey, song.sourceKey)
        assertEquals(entry.durationMs, song.durationMs)
    }

    @Test
    fun cachedQualityIsBoundToPlatformAndSong() {
        assertEquals("320k", entry().quality)
        assertEquals("flac", entry("online:kg:hash|flac").quality)
        assertEquals("", entry("online:tx:hash|flac").quality)
        assertEquals("", entry("online:kg:other|flac").quality)
    }

    @Test
    fun legacyUrlDoesNotBecomeAQuality() {
        assertEquals("", entry("https://example.com/song.mp3").quality)
    }
}
