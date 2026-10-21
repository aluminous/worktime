package us.alumino.worktime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import us.alumino.worktime.data.Location

enum class ChipSize { Small, Medium }

/** Chip fill and text colours; colour 0 (not yet styled) falls back to the theme's neutral. */
@Composable
fun chipColors(argb: Int): Pair<Color, Color> =
    if (argb == 0) MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    else Color(argb) to Color(LocationStyle.onColor(argb))

/** A location as a filled pill: icon, then name, in the location's colour. */
@Composable
fun LocationChip(location: Location, modifier: Modifier = Modifier, size: ChipSize = ChipSize.Small) {
    LocationChip(location.name, location.color, location.icon, modifier, size)
}

@Composable
fun LocationChip(
    name: String,
    color: Int,
    icon: String,
    modifier: Modifier = Modifier,
    size: ChipSize = ChipSize.Small,
) {
    val (fill, on) = chipColors(color)
    val style = when (size) {
        ChipSize.Small -> MaterialTheme.typography.labelMedium
        ChipSize.Medium -> MaterialTheme.typography.labelLarge
    }
    Surface(modifier, shape = CircleShape, color = fill, contentColor = on) {
        Row(
            Modifier.padding(
                horizontal = if (size == ChipSize.Small) 8.dp else 10.dp,
                vertical = if (size == ChipSize.Small) 2.dp else 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon.isNotEmpty()) Text(icon, style = style)
            Text(name, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Just the coloured circle with the icon, for tight spots (rows, legends). */
@Composable
fun LocationDot(location: Location, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    LocationDot(location.color, location.icon, modifier, size)
}

@Composable
fun LocationDot(color: Int, icon: String, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    val (fill, on) = chipColors(color)
    Box(modifier.size(size).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        if (icon.isNotEmpty()) {
            // Glyph at ~55 % of the dot, in dp so font scaling can't overflow it.
            val fontSize = with(LocalDensity.current) { (size * 0.55f).toSp() }
            Text(icon, color = on, style = TextStyle(fontSize = fontSize, lineHeight = fontSize))
        }
    }
}
