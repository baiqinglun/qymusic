package com.qymusic.player.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.qymusic.player.data.AppSettings
import com.qymusic.player.data.LyricWordAnimationStyle
import com.qymusic.player.lyrics.LyricLine
import com.qymusic.player.lyrics.Lyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LyricSettingsInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changingStylesWhileSettingsAreOpenDoesNotSeekAndClosingRestoresSeek() {
        var style by mutableStateOf(LyricWordAnimationStyle.HIGHLIGHT)
        var settingsOpen by mutableStateOf(true)
        var position by mutableLongStateOf(6_500L)
        var seekCount = 0
        val lyrics = Lyrics(
            lines = listOf(LyricLine(1_000, "第一句"), LyricLine(6_000, "第二句"), LyricLine(12_000, "第三句")),
            rawText = "第一句\n第二句\n第三句",
            isSynchronized = true,
        )
        compose.setContent {
            LyricsPanel(
                lyricsState = LyricsUiState.Ready(lyrics),
                positionMs = position,
                settings = AppSettings(lyricWordAnimationStyle = style),
                animate = false,
                lyricInteractionEnabled = !settingsOpen,
                onPlayFrom = { position = it; seekCount++ },
                modifier = Modifier.fillMaxSize().testTag("lyrics"),
            )
        }
        for (candidate in LyricWordAnimationStyle.entries) {
            compose.runOnIdle { style = candidate }
            compose.onNodeWithTag("lyrics").performTouchInput { click(center) }
            compose.runOnIdle {
                assertEquals("切换样式时不能跳播：$candidate", 0, seekCount)
                assertEquals(6_500L, position)
            }
        }
        compose.runOnIdle { style = LyricWordAnimationStyle.HIGHLIGHT; settingsOpen = false }
        compose.onNodeWithTag("lyrics").performTouchInput { click(center) }
        compose.runOnIdle { assertTrue("关闭设置后歌词点选仍应可用", seekCount > 0) }
    }
}
