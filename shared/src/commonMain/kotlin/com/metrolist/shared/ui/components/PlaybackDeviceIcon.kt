package com.metrolist.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.logo_foreground
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.icons.MetrolistIconsBrand
import org.jetbrains.compose.resources.painterResource

/** Null when the device does not say what it is. */
val CastDeviceKind?.icon: ImageVector?
    get() =
        when (this) {
            CastDeviceKind.COMPUTER -> MetrolistIcons.Outlined.Computer
            CastDeviceKind.PHONE -> MetrolistIcons.Outlined.Smartphone
            CastDeviceKind.TABLET -> MetrolistIcons.Outlined.Tablet
            CastDeviceKind.WATCH -> MetrolistIcons.Outlined.Watch
            CastDeviceKind.TV -> MetrolistIcons.Outlined.Tv
            CastDeviceKind.SPEAKER -> MetrolistIcons.Outlined.Speaker
            CastDeviceKind.CAR -> MetrolistIcons.Outlined.DirectionsCar
            CastDeviceKind.GAME_CONSOLE -> MetrolistIcons.Outlined.SportsEsports
            null -> null
        }

private val SpotifyGreen = Color(0xFF1ED760)

/** The device with a badge for what plays on it: Spotify, this app, or a cast receiver. */
@Composable
fun PlaybackDeviceIcon(
    kind: CastDeviceKind?,
    protocol: CastProtocol,
) {
    val colors = MaterialTheme.colorScheme
    val isApp = protocol == CastProtocol.SPOTIFY || protocol == CastProtocol.METROLIST
    Box(Modifier.size(40.dp)) {
        Box(Modifier.size(40.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                kind.icon ?: if (isApp) MetrolistIcons.Outlined.Devices else MetrolistIcons.Outlined.Cast,
                contentDescription = null,
                tint = colors.onSecondaryContainer,
            )
        }
        // A receiver of an unknown kind already has the cast icon.
        if (!isApp && kind == null) return@Box
        Box(
            Modifier.align(Alignment.BottomEnd).size(18.dp).background(colors.surfaceContainerLowest, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            when (protocol) {
                CastProtocol.SPOTIFY -> {
                    Icon(MetrolistIconsBrand.Spotify, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(14.dp))
                }

                CastProtocol.METROLIST -> {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(colors.primary), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(Res.drawable.logo_foreground),
                            contentDescription = null,
                            tint = colors.onPrimary,
                            modifier = Modifier.requiredSize(12.dp),
                        )
                    }
                }

                else -> {
                    Icon(
                        MetrolistIcons.Outlined.Cast,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}
