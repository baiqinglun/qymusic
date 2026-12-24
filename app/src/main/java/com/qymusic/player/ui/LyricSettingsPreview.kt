package com.qymusic.player.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qymusic.player.R
import com.qymusic.player.data.LyricAlignment
import com.qymusic.player.data.LyricWordAnimationStyle

@StringRes
internal fun lyricStyleLabel(style: LyricWordAnimationStyle): Int = when (style) {
    LyricWordAnimationStyle.HIGHLIGHT -> R.string.lyric_word_animation_highlight
    LyricWordAnimationStyle.STAR -> R.string.lyric_word_animation_star
    LyricWordAnimationStyle.RETRO -> R.string.lyric_style_retro
    LyricWordAnimationStyle.GRAVITY -> R.string.lyric_style_gravity
    LyricWordAnimationStyle.IMMERSIVE -> R.string.lyric_style_immersive
    LyricWordAnimationStyle.COLLAGE -> R.string.lyric_style_collage
    LyricWordAnimationStyle.DEPTH -> R.string.lyric_style_depth
    LyricWordAnimationStyle.GEARS -> R.string.lyric_style_gears
}

@StringRes
internal fun lyricAlignmentLabel(alignment: LyricAlignment): Int = when (alignment) {
    LyricAlignment.LEFT -> R.string.lyric_align_left
    LyricAlignment.CENTER -> R.string.lyric_align_center
    LyricAlignment.RIGHT -> R.string.lyric_align_right
}

@Composable
internal fun LyricSettingHeader(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface)
        Text(value, modifier = Modifier.padding(start = 12.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End, maxLines = 1)
    }
}

/** 每张缩略图是可直接选择的效果示意，两个设置入口保持相同顺序和内容。 */
@Composable
internal fun LyricStylePicker(selected: LyricWordAnimationStyle, onSelected: (LyricWordAnimationStyle) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LyricWordAnimationStyle.entries.forEach { style ->
            val isSelected = style == selected
            Column(
                modifier = Modifier.width(128.dp).clip(RoundedCornerShape(10.dp))
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelected(style) })
                    .then(if (isSelected) Modifier
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = .22f))
                        .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp))
                    else Modifier)
                    .padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(modifier = Modifier.fillMaxWidth().height(78.dp)) {
                    LyricStyleThumbnail(style, modifier = Modifier.fillMaxSize())
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(21.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp),
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(lyricStyleLabel(style)),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(3.dp))
            }
        }
    }
}

@Composable
private fun LyricStyleThumbnail(style: LyricWordAnimationStyle, modifier: Modifier = Modifier) {
    val background = when (style) {
        LyricWordAnimationStyle.DEPTH -> listOf(Color(0xFF142D42), Color(0xFF303E5C))
        LyricWordAnimationStyle.IMMERSIVE -> listOf(Color(0xFF34202B), Color(0xFF453A36))
        else -> listOf(Color(0xFF332C3B), Color(0xFF5B4556))
    }
    Box(
        modifier = modifier.clip(RoundedCornerShape(6.dp))
            .background(Brush.linearGradient(background)),
        contentAlignment = Alignment.Center,
    ) {
        when (style) {
            LyricWordAnimationStyle.HIGHLIGHT, LyricWordAnimationStyle.STAR -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (style == LyricWordAnimationStyle.STAR) {
                        Icon(Icons.Rounded.Star, contentDescription = null,
                            modifier = Modifier.size(12.dp), tint = Color(0xFFFFD07C))
                    } else {
                        PreviewText(stringResource(R.string.lyric_preview_previous), Color.White.copy(alpha = .32f), 8)
                        Spacer(Modifier.height(5.dp))
                    }
                    PreviewText(stringResource(R.string.lyric_preview_main), Color.White, 12, FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    PreviewText(stringResource(R.string.lyric_preview_next), Color.White.copy(alpha = .35f), 8)
                }
            }
            LyricWordAnimationStyle.RETRO -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PreviewText(">", Color(0xFFFFB8CB), 12)
                    Text(stringResource(R.string.lyric_preview_main),
                        modifier = Modifier.background(Color(0xFFE3A0B5)).padding(horizontal = 2.dp),
                        color = Color(0xFF25131B), fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            LyricWordAnimationStyle.GRAVITY -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    PreviewPaper("音", Color(0xFFF2C9CA), Color(0xFF454250), -7f)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        PreviewPaper("乐", Color(0xFFC8DDCF), Color(0xFF454250), 5f)
                        PreviewPaper("流", Color(0xFFE7C895), Color(0xFF454250), -4f)
                    }
                    PreviewPaper("动", Color(0xFFD4D8EC), Color(0xFF454250), 7f)
                }
            }
            LyricWordAnimationStyle.GEARS -> {
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.height * .66f
                    drawPath(gearOutline(radius), color = Color(0xAA51433E))
                    drawPath(gearOutline(radius), color = Color(0xFFFFD994),
                        style = Stroke(width = 1.5.dp.toPx()))
                    drawCircle(Color(0x88FFD994), radius * .72f, center = Offset.Zero,
                        style = Stroke(width = 1.dp.toPx()))
                }
                Column(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    PreviewText(stringResource(R.string.lyric_preview_main), Color.White, 10, FontWeight.Bold)
                    PreviewText(stringResource(R.string.lyric_preview_next), Color.White.copy(alpha = .42f), 8)
                }
            }
            LyricWordAnimationStyle.COLLAGE -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PreviewPaper("音", Color(0xFF414D3F), Color(0xFFF4E799), -3f)
                    PreviewPaper("乐", Color(0xFFF3E7DB), Color(0xFF46506B), 4f)
                    PreviewPaper("流", Color(0xFFF3DCD1), Color(0xFF9B464C), -2f)
                    PreviewPaper("动", Color(0xFF687C6A), Color.White, 3f)
                }
            }
            LyricWordAnimationStyle.IMMERSIVE, LyricWordAnimationStyle.DEPTH -> {
                val accent = if (style == LyricWordAnimationStyle.DEPTH) Color(0xFF8EC2FF) else Color(0xFFFFB68A)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PreviewText(stringResource(R.string.lyric_preview_previous), accent.copy(alpha = .22f), 8)
                    Spacer(Modifier.height(7.dp))
                    Row {
                        PreviewText("音乐", accent, 12, FontWeight.SemiBold)
                        PreviewText("流动", Color(0xFFF5ECF1), 12, FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(5.dp))
                    PreviewText(stringResource(R.string.lyric_preview_next), Color.White.copy(alpha = .32f), 8)
                }
            }
        }
    }
}

@Composable
private fun PreviewPaper(text: String, paper: Color, ink: Color, rotation: Float) {
    Text(text, modifier = Modifier.rotate(rotation).background(paper).padding(horizontal = 3.dp, vertical = 1.dp),
        color = ink, fontSize = 11.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
}

@Composable
private fun PreviewText(text: String, color: Color, size: Int, weight: FontWeight = FontWeight.Normal) {
    Text(text, color = color, fontSize = size.sp, fontWeight = weight,
        lineHeight = (size + 2).sp, maxLines = 1)
}

