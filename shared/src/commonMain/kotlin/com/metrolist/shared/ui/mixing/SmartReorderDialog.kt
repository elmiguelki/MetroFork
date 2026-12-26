package com.metrolist.shared.ui.mixing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.playlist_reorder
import com.metrolist.shared.generated.resources.smart_reorder
import com.metrolist.shared.generated.resources.smart_reorder_analyze
import com.metrolist.shared.generated.resources.smart_reorder_analyzed
import com.metrolist.shared.generated.resources.smart_reorder_desc
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.canAnalyzeMix
import com.metrolist.shared.playback.smartMixOrder
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.analysisFailed
import com.metrolist.shared.ui.components.analysisSummary
import com.metrolist.shared.ui.components.rememberSongTempos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** Sorts a mixed playlist by tempo and key. Songs without an analysis yet can be analyzed first. */
@Composable
fun SmartReorderDialog(
    playlistId: String,
    songs: List<SongItem>,
    onAnalyze: (List<SongItem>) -> Unit,
    onReorder: (List<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val tempos = rememberSongTempos(remember(songs) { songs.map(SongItem::id) })
    val customTransitions = rememberMixingTransitions(playlistId, enabled = true).keys
    val playable = remember(songs) { songs.filterNot { it.isUnavailable }.distinctBy(SongItem::id) }
    val analyzed = playable.count { it.id in tempos }
    val missing = playable.filter { it.canAnalyzeMix && it.id !in tempos && !analysisFailed(it) }
    var isAnalyzing by remember { mutableStateOf(false) }
    var isSorting by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.smart_reorder)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(Res.string.smart_reorder_desc))
                if (analyzed < playable.size) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(Res.string.smart_reorder_analyzed, analyzed, playable.size))
                        if (isAnalyzing) {
                            LinearProgressIndicator(progress = { analyzed.toFloat() / playable.size }, modifier = Modifier.fillMaxWidth())
                            analysisSummary()?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        } else if (missing.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    isAnalyzing = true
                                    onAnalyze(missing)
                                },
                            ) { Text(stringResource(Res.string.smart_reorder_analyze)) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = analyzed > 1 && !isSorting,
                onClick = {
                    isSorting = true
                    scope.launch {
                        onReorder(withContext(Dispatchers.Default) { smartMixOrder(songs, tempos, customTransitions) })
                    }
                },
            ) { Text(stringResource(Res.string.playlist_reorder)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } },
    )
}
