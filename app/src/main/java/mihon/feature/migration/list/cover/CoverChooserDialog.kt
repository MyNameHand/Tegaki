package mihon.feature.migration.list.cover

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.manga.components.MangaCover
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

/** The name shown for where [measure] comes from. */
@Composable
fun coverLabel(measure: CoverMeasure): String =
    if (measure.origin == CoverOrigin.CURRENT) stringResource(KMR.strings.coverChooser_current) else measure.label

/** Tegaki: every cover found for a migrating entry, with what was measured; tap one to use it. */
@Composable
fun CoverChooserDialog(
    choice: CoverChoice,
    onChoose: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(KMR.strings.coverChooser_title)) },
        text = {
            when {
                choice.searching -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                choice.candidates.isEmpty() -> Text(stringResource(KMR.strings.coverChooser_nothingFound))
                else -> CoverGrid(choice, onChoose, onDismissRequest)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_close)) }
        },
    )
}

@Composable
private fun CoverGrid(choice: CoverChoice, onChoose: (String) -> Unit, onDismissRequest: () -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(choice.candidates, key = { it.measure.url }) { found ->
            val selected = found.measure.url == choice.picked?.measure?.url
            CoverCandidate(found, selected) {
                onChoose(found.measure.url)
                onDismissRequest()
            }
        }
    }
}

@Composable
private fun CoverCandidate(found: CoverFinder.Found, selected: Boolean, onClick: () -> Unit) {
    val m = found.measure
    Column(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .border(
                if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(0.dp, Color.Transparent),
                MaterialTheme.shapes.small,
            )
            .clickable(onClick = onClick)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        AsyncImage(
            model = found.preview,
            contentDescription = coverLabel(m),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(MangaCover.Book.ratio)
                .clip(MaterialTheme.shapes.extraSmall),
        )
        Text(
            text = coverLabel(m),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else null,
            maxLines = 1,
        )
        Text(stringResource(KMR.strings.coverChooser_size, m.width, m.height), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(KMR.strings.coverChooser_detail, m.detailWidth), style = MaterialTheme.typography.bodySmall)
        m.jpegQuality?.let {
            Text(stringResource(KMR.strings.coverChooser_jpeg, it), style = MaterialTheme.typography.bodySmall)
        }
        m.flags.forEach { flag ->
            Text(
                text = stringResource(
                    when (flag) {
                        CoverFlag.BLACK_AND_WHITE -> KMR.strings.coverChooser_flag_blackAndWhite
                        CoverFlag.NOT_COVER_SHAPED -> KMR.strings.coverChooser_flag_notCoverShaped
                        CoverFlag.ENLARGED -> KMR.strings.coverChooser_flag_enlarged
                        CoverFlag.COMPRESSED -> KMR.strings.coverChooser_flag_compressed
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
