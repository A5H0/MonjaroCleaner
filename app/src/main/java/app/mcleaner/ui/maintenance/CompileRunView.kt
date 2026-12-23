package app.mcleaner.ui.maintenance

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.maintenance.CompileProgress
import app.mcleaner.core.maintenance.CompileStage
import app.mcleaner.core.maintenance.CompileStep
import app.mcleaner.ui.common.MinTouch
import app.mcleaner.ui.theme.Palette
import kotlinx.coroutines.delay

/** A compile run on screen: the app in work, a bar with a segment per app, and the state of each app. */
@Composable
internal fun CompileRunView(
    ui: MaintenanceUi,
    steps: List<CompileStep>,
    progress: CompileProgress?,
    loadIcon: suspend (String) -> ImageBitmap?,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = { pkg: String -> ui.labels[pkg] ?: pkg }
    // Before the compile (start-up is measured) there is no progress yet, after it the report has the results.
    val stage = { pkg: String ->
        progress?.stage(pkg) ?: when (ui.lastCompile?.outcomes?.firstOrNull { it.packageName == pkg }?.ok) {
            true -> CompileStage.DONE
            false -> CompileStage.FAILED
            null -> CompileStage.WAITING
        }
    }
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Accent.copy(alpha = 0.08f)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CurrentIcon(progress?.current, loadIcon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    ui.measuring ?: progress?.let { CompileText.headline(it, name) } ?: tr("Готовлюсь к компиляции…", "Getting ready to compile…"),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ui.stopping && ui.measuring != null) {
                    // Android may let go of the app only after its own 10 s timer, see LaunchMeter.
                    Text(
                        tr("Закрываю приложение, это может занять до 15 секунд.", "Closing the app, this can take up to 15 seconds."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (progress?.current != null) {
                    PlaceAndTime(progress)
                    Text(
                        if (ui.stopping) tr("Остановлюсь, когда закончу это приложение.", "Will stop once this app is finished.")
                        else tr("Большие приложения, например навигатор, компилируются несколько минут.", "Large apps such as a navigator take several minutes."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // The weekly run belongs to the background worker: this screen cannot stop it.
            if (ui.runSteps.isNotEmpty()) {
                OutlinedButton(onClick = onStop, enabled = !ui.stopping, modifier = Modifier.heightIn(min = MinTouch)) {
                    Text(if (ui.stopping) tr("Останавливаю…", "Stopping…") else tr("Остановить", "Stop"))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (steps.size > 30) 1.dp else 4.dp)) {
            steps.forEach { Segment(stage(it.packageName), Modifier.weight(1f)) }
        }
        Column {
            steps.forEach { step ->
                val s = stage(step.packageName)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StageIcon(s)
                    Text(
                        name(step.packageName),
                        Modifier.weight(1f),
                        fontWeight = if (s == CompileStage.RUNNING) FontWeight.Bold else null,
                        color = if (s == CompileStage.WAITING) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(CompileText.stage(s, ui.statuses[step.packageName], step.mode), color = stageColor(s))
                }
            }
        }
    }
}

/** «2 из 5 · 0:42». Apart from the rest: only this text is drawn again every second. */
@Composable
private fun PlaceAndTime(p: CompileProgress) {
    val elapsed by produceState(0L, p.currentSinceMs) {
        while (true) {
            value = SystemClock.elapsedRealtime() - p.currentSinceMs
            delay(1000)
        }
    }
    Text(
        tr("${p.done + 1} из ${p.total}", "${p.done + 1} of ${p.total}") + " · " + CompileText.elapsed(elapsed),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun stageColor(s: CompileStage) = when (s) {
    CompileStage.WAITING -> MaterialTheme.colorScheme.onSurfaceVariant
    CompileStage.RUNNING -> Palette.Accent
    CompileStage.DONE -> Palette.Good
    CompileStage.FAILED -> Palette.Warn
}

/** The icon of the app in work inside a turning ring; the ring alone between apps. */
@Composable
private fun CurrentIcon(pkg: String?, loadIcon: suspend (String) -> ImageBitmap?) {
    val icon by produceState<ImageBitmap?>(null, pkg) { value = pkg?.let { loadIcon(it) } }
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 4.dp)
        val bmp = icon
        if (bmp != null) Image(bmp, contentDescription = null, Modifier.size(36.dp))
        else if (pkg != null) Icon(Icons.Outlined.Android, contentDescription = null)
    }
}

@Composable
private fun Segment(stage: CompileStage, modifier: Modifier) {
    val shape = modifier.height(10.dp).clip(RoundedCornerShape(5.dp))
    when (stage) {
        CompileStage.RUNNING -> LinearProgressIndicator(shape, color = Palette.Accent, trackColor = Palette.Accent.copy(alpha = 0.25f))
        CompileStage.WAITING -> Box(shape.background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)))
        else -> Box(shape.background(stageColor(stage)))
    }
}

@Composable
private fun StageIcon(stage: CompileStage) {
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        when (stage) {
            CompileStage.WAITING -> Icon(Icons.Outlined.Schedule, contentDescription = null, tint = stageColor(stage))
            CompileStage.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
            CompileStage.DONE -> Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = stageColor(stage))
            CompileStage.FAILED -> Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = stageColor(stage))
        }
    }
}
