package app.pwhs.blockads.ui.browser.component

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pwhs.blockads.R
import app.pwhs.blockads.ui.browser.download.DownloadItem
import app.pwhs.blockads.ui.browser.download.DownloadPhase

/** Progress cards for the downloads of this browser, like the download bar in Chrome. */
@Composable
fun DownloadProgressBanner(
    items: List<DownloadItem>,
    onCancel: (Long) -> Unit,
    onOpen: (Long) -> Unit,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Newest two downloads; older ones keep downloading, the system list shows them too.
        items.takeLast(2).forEach { item ->
            DownloadCard(
                item = item,
                onCancel = { onCancel(item.id) },
                onOpen = { onOpen(item.id) },
                onDismiss = { onDismiss(item.id) }
            )
        }
    }
}

@Composable
private fun DownloadCard(
    item: DownloadItem,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val done = item.phase == DownloadPhase.Done
    val failed = item.phase == DownloadPhase.Failed

    val detail = when {
        done -> stringResource(R.string.browser_dl_done)
        failed -> stringResource(R.string.browser_dl_failed)
        item.waiting && item.downloadedBytes == 0L -> stringResource(R.string.browser_dl_starting)
        item.waiting -> stringResource(R.string.browser_dl_waiting)
        item.totalBytes > 0L -> stringResource(
            R.string.browser_dl_progress,
            Formatter.formatShortFileSize(context, item.downloadedBytes),
            Formatter.formatShortFileSize(context, item.totalBytes),
            Formatter.formatShortFileSize(context, item.bytesPerSecond)
        )
        else -> stringResource(
            R.string.browser_dl_progress_unknown,
            Formatter.formatShortFileSize(context, item.downloadedBytes),
            Formatter.formatShortFileSize(context, item.bytesPerSecond)
        )
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (done) Modifier.clickable(onClick = onOpen) else Modifier)
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = when {
                    done -> Icons.Default.CheckCircle
                    failed -> Icons.Default.Warning
                    else -> Icons.Default.Download
                },
                contentDescription = null,
                tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!done && !failed) {
                    if (item.progress >= 0f && !item.waiting) {
                        LinearProgressIndicator(
                            progress = { item.progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        )
                    }
                }
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = if (done || failed) onDismiss else onCancel) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(
                        if (done || failed) R.string.browser_dl_dismiss else R.string.browser_dl_cancel
                    ),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
