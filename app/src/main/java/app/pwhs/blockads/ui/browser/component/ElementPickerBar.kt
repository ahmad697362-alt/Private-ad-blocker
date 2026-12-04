package app.pwhs.blockads.ui.browser.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pwhs.blockads.R

/**
 * The "Hide element" controls. They are real app buttons shown under the page while the picker is
 * open, so they cannot be covered or scaled by the web page. The page only highlights the element.
 */
@Composable
fun ElementPickerBar(
    selector: String,
    matches: Int,
    canWider: Boolean,
    canNarrower: Boolean,
    onWider: () -> Unit,
    onNarrower: () -> Unit,
    onHide: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (selector.isBlank()) {
                Text(
                    text = stringResource(R.string.browser_picker_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text(
                    text = stringResource(R.string.browser_picker_selected, selector, matches),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val buttonPadding = PaddingValues(horizontal = 4.dp)
                val buttonShape = RoundedCornerShape(14.dp)

                OutlinedButton(
                    onClick = onCancel,
                    shape = buttonShape,
                    contentPadding = buttonPadding,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Text(
                        text = stringResource(R.string.browser_picker_cancel),
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                FilledTonalButton(
                    onClick = onWider,
                    enabled = canWider,
                    shape = buttonShape,
                    contentPadding = buttonPadding,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Text(
                        text = "↑ " + stringResource(R.string.browser_picker_wider),
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                FilledTonalButton(
                    onClick = onNarrower,
                    enabled = canNarrower,
                    shape = buttonShape,
                    contentPadding = buttonPadding,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Text(
                        text = "↓ " + stringResource(R.string.browser_picker_narrower),
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                Button(
                    onClick = onHide,
                    enabled = selector.isNotBlank(),
                    shape = buttonShape,
                    contentPadding = buttonPadding,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Text(
                        text = stringResource(R.string.browser_picker_hide),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
