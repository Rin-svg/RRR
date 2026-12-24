package com.rrr.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.CompatibilityMessages
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.IncompatibilityCode
import com.rrr.app.compatibility.PhoneCapabilities
import com.rrr.app.ui.components.DeviceIcon
import com.rrr.app.ui.description
import com.rrr.app.ui.displayName
import com.rrr.app.ui.theme.RrrBlue
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrGreen
import com.rrr.app.ui.theme.RrrPurple
import com.rrr.app.ui.theme.RrrRed
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim

@Composable
fun DeviceSelectScreen(
    capabilities: PhoneCapabilities,
    onSelect: (Device) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                Text(
                    text = "RRR",
                    style = TextStyle(
                        brush = Brush.horizontalGradient(listOf(RrrCyan, RrrPurple)),
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Black,
                    ),
                )
                Text(
                    text = "Ton téléphone devient la manette, le clavier ou la souris de ton PC.",
                    color = RrrTextDim,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))
                StepLabel("1 / 3  •  Choisis le périphérique")
                if (!capabilities.bluetoothHidDevice) {
                    Spacer(Modifier.height(8.dp))
                    InfoBox(
                        text = CompatibilityMessages.messageFor(IncompatibilityCode.BT_HID_UNAVAILABLE) +
                            " Le Wi-Fi et l'USB restent disponibles."
                    )
                }
            }
        }
        items(Device.entries) { device ->
            DeviceCard(device = device, onClick = { onSelect(device) })
        }
    }
}

@Composable
private fun DeviceCard(device: Device, onClick: () -> Unit) {
    val unsupported = device == Device.PS3
    val accent = when (device) {
        Device.KEYBOARD -> RrrCyan
        Device.MOUSE -> RrrBlue
        Device.XBOX -> RrrGreen
        Device.PS3 -> RrrRed
        Device.PS4 -> RrrBlue
        Device.PS5 -> RrrPurple
    }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(122.dp)
            .clip(shape)
            .background(RrrSurface)
            .border(1.dp, if (unsupported) RrrRed.copy(alpha = 0.4f) else RrrBorder, shape)
            .clickable { onClick() }
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box {
            DeviceIcon(device = device, color = if (unsupported) RrrRed.copy(alpha = 0.6f) else accent)
        }
        Column {
            Text(
                text = device.displayName(),
                color = if (unsupported) RrrText.copy(alpha = 0.75f) else RrrText,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = device.description(),
                color = if (unsupported) RrrRed else RrrTextDim,
                fontSize = 11.sp,
            )
        }
    }
}
