package com.qymusic.player.ui

import com.qymusic.player.lyrics.LyricLine
import com.qymusic.player.lyrics.LyricSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GravityLyricTimingTest {
    @Test fun wordsFollowLineTimingAndKeepEnglishWords() {
        val words = gravityLyricWords(LyricLine(1000, "你好 hello world"), 5000)
        assertEquals(listOf("你", "好", "hello", "world"), words.map { it.text })
        assertEquals(1000L, words.first().timeMs)
        assertTrue(words.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        assertTrue(words.last().timeMs < 5000)
    }

    @Test fun segmentTimesAndSurrogateCharactersAreRespected() {
        val line = LyricLine(1000, "你🎵好", listOf(
            LyricSegment(1000, "你"), LyricSegment(2000, "🎵"), LyricSegment(3000, "好"),
        ))
        val words = gravityLyricWords(line, 4000)
        assertEquals(listOf("你", "🎵", "好"), words.map { it.text })
        assertEquals(listOf(1000L, 2000L, 3000L), words.map { it.timeMs })
    }

    @Test fun longLinesAreGroupedWithoutLosingCharacters() {
        val text = "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十"
        val words = gravityLyricWords(LyricLine(0, text), 10000)
        assertTrue(words.size <= 18)
        assertEquals(text, words.joinToString("") { it.text })
        assertTrue(gravityLyricWords(LyricLine(0, "  "), null).isEmpty())
    }
}
