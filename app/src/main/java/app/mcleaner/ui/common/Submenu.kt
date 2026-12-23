package app.mcleaner.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mcleaner.core.i18n.tr
import app.mcleaner.ui.theme.Palette

enum class Tone { PLAIN, GOOD, WARN }

/** The main thing about a submenu, on its heading; [Tone.WARN]: something in it needs the user. */
data class Summary(val text: String, val tone: Tone = Tone.PLAIN)

/** A block of a screen that is always open. */
@Composable
fun ScreenCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
)

/** A block of a screen that folds. */
@Composable
fun FoldCard(
    title: String,
    summary: Summary,
    folded: Boolean,
    onFold: (Boolean) -> Unit,
    info: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface),
) {
    FoldHeader(title, MaterialTheme.typography.titleMedium, summary, folded, onFold, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), info)
    if (!folded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** A submenu inside a [FoldCard] or a [ScreenCard]: a lighter plate. */
@Composable
fun FoldPlate(
    title: String,
    summary: Summary,
    folded: Boolean,
    onFold: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
) {
    FoldHeader(title, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), summary, folded, onFold, Modifier.padding(horizontal = 12.dp))
    if (!folded) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** The look of an open [FoldPlate], for a part that does not fold. */
@Composable
fun Plate(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    content = content,
)

@Composable
private fun FoldHeader(
    title: String,
    style: TextStyle,
    summary: Summary,
    folded: Boolean,
    onFold: (Boolean) -> Unit,
    padding: Modifier,
    info: @Composable () -> Unit = {},
) = Row(
    Modifier.fillMaxWidth().clickable(onClickLabel = if (folded) tr("Развернуть", "Expand") else tr("Свернуть", "Collapse")) { onFold(!folded) }
        .then(padding).heightIn(min = MinTouch),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, style = style)
    info()
    Text(
        summary.text,
        Modifier.weight(1f).padding(horizontal = 12.dp),
        color = summary.tone.color(),
        textAlign = TextAlign.End,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Icon(
        if (folded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Tone.color(): Color = when (this) {
    Tone.PLAIN -> MaterialTheme.colorScheme.onSurfaceVariant
    Tone.GOOD -> Palette.Good
    Tone.WARN -> Palette.Warn
}
