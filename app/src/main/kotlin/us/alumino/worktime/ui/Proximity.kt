package us.alumino.worktime.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/** Rough proximity bucket for an RSSI reading. Deliberately coarse: no distance estimate. */
enum class Proximity(val bars: Int, val label: String) {
    SAME_ROOM(3, "same room"),
    NEARBY(2, "nearby"),
    WEAK(1, "weak");

    companion object {
        /** >= −55 same room, −70..−56 nearby, below −70 weak. */
        fun of(rssi: Int): Proximity = when {
            rssi >= -55 -> SAME_ROOM
            rssi >= -70 -> NEARBY
            else -> WEAK
        }
    }
}

/** Three ascending bars, [Proximity.bars] of them filled; sized to sit inline with bodyMedium. */
@Composable
fun SignalBars(rssi: Int, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val p = Proximity.of(rssi)
    Canvas(modifier.size(width = 14.dp, height = 14.dp).semantics { contentDescription = p.label }) {
        val gap = size.width / 7
        val barW = (size.width - 2 * gap) / 3
        val radius = CornerRadius(barW / 4)
        for (i in 0 until 3) {
            val h = size.height * (i + 1) / 3
            drawRoundRect(
                color = if (i < p.bars) color else color.copy(alpha = 0.25f),
                topLeft = Offset(i * (barW + gap), size.height - h),
                size = Size(barW, h),
                cornerRadius = radius,
            )
        }
    }
}

/** Bars + "−62 dBm · nearby" in one row; [color] defaults to the current content color. */
@Composable
fun RssiReading(
    rssi: Int,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    val c = if (color.isSpecified) color else LocalContentColor.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        SignalBars(rssi, color = c)
        Spacer(Modifier.width(4.dp))
        Text(Format.dbmProximity(rssi), color = c, style = style)
    }
}
