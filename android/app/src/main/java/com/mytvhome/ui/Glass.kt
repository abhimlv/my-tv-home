package com.mytvhome.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The pre-blurred copy of the current background and the root size it is stretched to. */
class GlassSource(val blurred: ImageBitmap?, val rootSize: IntSize, val dim: Float = 0f)

val LocalGlass = compositionLocalOf { GlassSource(null, IntSize.Zero) }

/**
 * "Frosted glass" without RenderEffect (API 31+; this TV is API 30): draw the matching region of a
 * 160x90 pre-blurred background behind the panel, then a soft tint and a top-lit hairline border.
 */
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(22.dp),
    tint: Color = Color.White.copy(alpha = 0.08f),
    darken: Float = 0.22f,
): Modifier = composed {
    val src = LocalGlass.current
    var pos by remember { mutableStateOf(Offset.Zero) }
    this
        .onGloballyPositioned { pos = it.positionInRoot() }
        .clip(shape)
        .drawBehind {
            val b = src.blurred
            if (b != null && src.rootSize.width > 0) {
                drawImage(
                    b,
                    srcOffset = IntOffset.Zero, srcSize = IntSize(b.width, b.height),
                    dstOffset = IntOffset(-pos.x.roundToInt(), -pos.y.roundToInt()),
                    dstSize = src.rootSize,
                    filterQuality = FilterQuality.Low,
                )
                drawRect(Color.Black.copy(alpha = (darken + src.dim).coerceAtMost(0.9f)))
            } else {
                drawRect(Color(0xCC1C232B))           // lightweight fallback
            }
            drawRect(tint)
        }
        .border(
            1.dp,
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.38f), Color.White.copy(alpha = 0.06f))),
            shape,
        )
}
