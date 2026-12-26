package com.metrolist.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.vector.ImageVector
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.shuffle
import com.metrolist.shared.generated.resources.smart_shuffle
import com.metrolist.shared.playback.LocalPlayerSession
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource

/** The shuffle button's icon and label, which change while smart shuffle is on. */
@Composable
internal fun shuffleIcon(): Pair<ImageVector, String> {
    val session = LocalPlayerSession.current
    val isSmart = session != null && session.smartShuffleEnabled.collectAsState().value
    return if (isSmart) {
        MetrolistIcons.Rounded.AutoAwesome to stringResource(Res.string.smart_shuffle)
    } else {
        MetrolistIcons.Rounded.Shuffle to stringResource(Res.string.shuffle)
    }
}
