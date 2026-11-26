package dev.zlt.companion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.zlt.companion.R
import dev.zlt.companion.data.ConnectionState
import dev.zlt.companion.data.NetModeState
import dev.zlt.companion.data.RouterStatus
import dev.zlt.companion.data.SignalHistory
import dev.zlt.companion.data.SignalLevel
import dev.zlt.companion.data.SignalReading
import dev.zlt.companion.net.NetworkMode
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignalTab(
    state: StatusUiState,
    onSelectMode: (NetworkMode) -> Unit,
    onRefresh: () -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = state.refreshing && state.everLoaded,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HeroCard(reading = state.status?.reading, everLoaded = state.everLoaded)

            val status = state.status
            if (status != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                ) {
                    StatTile(
                        icon = Icons.Outlined.Public,
                        label = stringResource(R.string.status_internet),
                        value = connectionWord(status.connection),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    StatTile(
                        icon = Icons.Outlined.CellTower,
                        label = stringResource(R.string.detail_network_type),
                        value = status.networkType.ifBlank { stringResource(R.string.detail_empty) },
                        sub = status.band.takeIf { it.isNotBlank() }
                            ?.let { stringResource(R.string.status_band, it) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }

            ModeCard(mode = state.mode, changingMode = state.changingMode, onSelect = onSelectMode)

            WalkTestCard(state.history)

            if (status != null) {
                ReadingsCard(status)
                if (!status.authed) {
                    Text(
                        text = status.note?.let { stringResource(R.string.status_open_data_note_reason, it) }
                            ?: stringResource(R.string.status_open_data_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = state.lastUpdatedEpochMs?.let {
                    stringResource(R.string.status_updated, formatTime(it))
                } ?: stringResource(R.string.status_checking),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

/**
 * The headline: bars and a word, big, with the dBm figure beside it. Someone
 * who does not know what RSRP is should still be able to read it at a glance.
 */
@Composable
private fun HeroCard(reading: SignalReading?, everLoaded: Boolean) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = stringResource(R.string.status_signal),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (reading == null) {
                Text(
                    text = stringResource(if (everLoaded) R.string.status_no_reading else R.string.status_checking),
                    style = MaterialTheme.typography.headlineMedium,
                )
                if (everLoaded) {
                    Text(
                        text = stringResource(R.string.status_no_reading_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                return@Column
            }

            val word = stringResource(qualityWord(reading.level))
            val tint = qualityColor(reading.level)
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignalBars(
                    bars = reading.bars,
                    tint = tint,
                    contentDescription = stringResource(
                        R.string.status_bars_description, word, reading.bars, SignalLevel.MAX_BARS,
                    ),
                    barWidth = 12.dp,
                    shortestBar = 14.dp,
                    barStep = 12.dp,
                    gap = 6.dp,
                )
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = word,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = tint,
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = reading.dbm.toString(),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.unit_dbm_metric, reading.metric.label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 3.dp),
                        )
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { reading.fraction },
                    color = tint,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    strokeCap = StrokeCap.Round,
                    drawStopIndicator = {},
                    gapSize = 0.dp,
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        reading.metric.floor.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        reading.metric.ceiling.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatTile(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
) {
    ElevatedCard(modifier = modifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(value, style = MaterialTheme.typography.titleMedium)
            if (sub != null) {
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ModeCard(mode: NetModeState?, changingMode: NetworkMode?, onSelect: (NetworkMode) -> Unit) {
    SectionCard(title = stringResource(R.string.status_network_mode)) {
        Text(
            text = when {
                mode == null -> stringResource(R.string.status_checking)
                mode.configured != null -> mode.configured.label
                mode.configuredRaw.isNotEmpty() -> stringResource(R.string.status_mode_unrecognised, mode.configuredRaw)
                else -> stringResource(R.string.status_mode_unknown)
            } + (mode?.currentNetwork?.takeIf { it.isNotEmpty() }
                ?.let { " · " + stringResource(R.string.status_on_now, it) } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        ModeControl(mode = mode, changingMode = changingMode, onSelect = onSelect)
    }
}

/**
 * The walk-test trace, ported from drawSpark() in the web dashboard: the last
 * fifteen minutes on a fixed -120..-45 dBm scale, RSRP in the quality colour
 * and RSSI faint behind it. Carry the phone around and watch it move.
 */
@Composable
private fun WalkTestCard(history: SignalHistory) {
    val samples = history.samples
    val caption = stringResource(if (history.hasRsrp) R.string.walk_caption_rsrp else R.string.walk_caption_rssi)
    SectionCard(
        title = stringResource(R.string.walk_title),
        trailing = {
            Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    ) {
        if (samples.size < 2) {
            Text(
                stringResource(R.string.walk_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 24.dp),
            )
            return@SectionCard
        }
        val latest = samples.last().let { it.rsrp ?: it.rssi }
        val metric = if (history.hasRsrp) dev.zlt.companion.data.SignalMetric.RSRP else dev.zlt.companion.data.SignalMetric.RSSI
        val lineColor = latest?.let { qualityColor(metric.levelFor(it)) } ?: MaterialTheme.colorScheme.outline
        val faint = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
        val grid = MaterialTheme.colorScheme.outlineVariant
        val description = stringResource(R.string.walk_description, samples.size)
        // Fair / good / excellent for whichever metric is drawn, from signal.js.
        val thresholds = if (history.hasRsrp) listOf(-100, -90, -80) else listOf(-75, -65, -55)

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .semantics { contentDescription = description },
        ) {
            val t0 = samples.first().atMs
            val span = (samples.last().atMs - t0).coerceAtLeast(1)
            val range = (SignalHistory.CEILING - SignalHistory.FLOOR).toFloat()
            fun y(v: Int) = size.height - ((v.coerceIn(SignalHistory.FLOOR, SignalHistory.CEILING) -
                SignalHistory.FLOOR) / range) * size.height
            fun x(t: Long) = (t - t0).toFloat() / span * size.width

            // Quality thresholds for the metric on screen, dashed.
            thresholds.forEach { level ->
                drawLine(
                    grid, Offset(0f, y(level)), Offset(size.width, y(level)),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
                )
            }
            fun trace(pick: (dev.zlt.companion.data.SignalSample) -> Int?, color: Color, width: Float) {
                val path = Path()
                var started = false
                samples.forEach { s ->
                    val v = pick(s)
                    if (v == null) {
                        started = false
                    } else if (!started) {
                        path.moveTo(x(s.atMs), y(v)); started = true
                    } else {
                        path.lineTo(x(s.atMs), y(v))
                    }
                }
                drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            trace({ it.rssi }, faint, 1.5.dp.toPx())
            if (history.hasRsrp) trace({ it.rsrp }, lineColor, 2.5.dp.toPx())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingsCard(status: RouterStatus) {
    val empty = stringResource(R.string.detail_empty)
    val items = listOf(
        stringResource(R.string.detail_rsrp) to status.rsrpDbm?.let { "$it dBm" },
        stringResource(R.string.detail_rssi) to status.rssiDbm?.let { "$it dBm" },
        stringResource(R.string.detail_snr) to status.snr.takeIf { it.isNotBlank() }?.let { "$it dB" },
        stringResource(R.string.detail_rsrq) to status.rsrq.takeIf { it.isNotBlank() }?.let { "$it dB" },
        stringResource(R.string.detail_band) to status.band,
        stringResource(R.string.detail_pci) to status.pci,
        stringResource(R.string.detail_device_bars) to status.deviceBars.takeIf { it.isNotBlank() }?.let { "$it / 5" },
        stringResource(R.string.detail_network_type) to status.networkType,
    )
    SectionCard(title = stringResource(R.string.readings_title)) {
        FlowRow(
            maxItemsInEachRow = 2,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items.forEach { (label, value) ->
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value?.takeIf { it.isNotBlank() } ?: empty, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun connectionWord(connection: ConnectionState): String = when (connection) {
    ConnectionState.Connected -> stringResource(R.string.status_connected)
    ConnectionState.Connecting -> stringResource(R.string.status_connecting)
    ConnectionState.Disconnected -> stringResource(R.string.status_disconnected)
    ConnectionState.Unknown -> stringResource(R.string.status_connection_unknown)
    is ConnectionState.Reported -> stringResource(R.string.status_connection_reported, connection.raw)
}

fun formatTime(epochMs: Long): String = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(epochMs))
