package com.rrr.app.ui.control

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.Mode
import com.rrr.app.ui.components.BatteryIcon
import com.rrr.app.ui.components.GearIcon
import com.rrr.app.ui.components.GlowDot
import com.rrr.app.ui.components.PowerIcon
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrGreen
import com.rrr.app.ui.theme.RrrGreenText
import com.rrr.app.ui.theme.RrrRed
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim
import kotlin.math.roundToInt

enum class ControlTab(val label: String) {
    GAMEPAD("MANETTE"),
    KEYBOARD("CLAVIER"),
    MOUSE("SOURIS"),
}

/** Barre d'état du haut, commune aux trois écrans de contrôle (maquette clavier / souris). */
@Composable
fun ControlTopBar(
    targetName: String,
    mode: Mode,
    latencyMs: Double?,
    activeTab: ControlTab,
    onSelectTab: (ControlTab) -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    reconnecting: Boolean = false,
) {
    val pillShape = RoundedCornerShape(50)
    val pillModifier = Modifier
        .clip(pillShape)
        .background(RrrSurface)
        .border(1.dp, RrrBorder, pillShape)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Pastille PC connecté / reconnexion
        Row(
            modifier = pillModifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            GlowDot(color = if (reconnecting) Color(0xFFF5B84B) else RrrGreen, size = 4.dp)
            Text(
                text = "PC WINDOWS",
                color = RrrText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = if (reconnecting) "  (Reconnexion…)" else "  (Connecté)",
                color = if (reconnecting) Color(0xFFF5B84B) else RrrGreenText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }

        // Pastille mode de connexion
        Row(
            modifier = pillModifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = modeLabel(mode),
                color = RrrText.copy(alpha = 0.85f),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }

        Spacer(Modifier.weight(1f))

        // Onglets Manette / Clavier / Souris
        Row(verticalAlignment = Alignment.CenterVertically) {
            ControlTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = tab.label,
                        color = if (selected) RrrCyan else RrrTextDim,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier
                            .width(34.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (selected) RrrCyan else Color.Transparent)
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        GearIcon(color = RrrTextDim)

        // Batterie + latence
        Row(
            modifier = pillModifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BatteryIcon(color = RrrGreenText)
            Text(
                text = latencyMs?.let { "${(it * 10).roundToInt() / 10.0} ms" } ?: "— ms",
                color = RrrText,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }

        // Bouton déconnecter
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable { onDisconnect() }
                .padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            PowerIcon(color = RrrRed)
        }
    }
}

fun modeLabel(mode: Mode): String = when (mode) {
    Mode.BLUETOOTH -> "BLUETOOTH"
    Mode.WIFI -> "WI-FI"
    Mode.USB -> "USB"
}
