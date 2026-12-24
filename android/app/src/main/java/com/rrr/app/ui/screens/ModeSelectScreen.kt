package com.rrr.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.CompatibilityMatrix
import com.rrr.app.compatibility.CompatibilityResult
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.compatibility.PhoneCapabilities
import com.rrr.app.ui.description
import com.rrr.app.ui.displayName
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrRed
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim

@Composable
fun ModeSelectScreen(
    device: Device,
    capabilities: PhoneCapabilities,
    checker: CompatibilityMatrix,
    onBack: () -> Unit,
    onContinue: (Mode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BackHeader(title = "Mode de connexion", onBack = onBack)
        StepLabel("2 / 3  •  Comment connecter ${device.displayName()} ?")
        Mode.entries.forEach { mode ->
            val result = checker.check(device, mode, capabilities)
            ModeCard(mode = mode, device = device, result = result, onClick = { onContinue(mode) })
        }
    }
}

@Composable
private fun ModeCard(
    mode: Mode,
    device: Device,
    result: CompatibilityResult,
    onClick: () -> Unit,
) {
    val compatible = result == CompatibilityResult.Compatible
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RrrSurface)
            .border(1.dp, if (compatible) RrrBorder else RrrRed.copy(alpha = 0.35f), shape)
            .clickable(enabled = compatible) { onClick() }
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = mode.displayName(),
                color = if (compatible) RrrText else RrrTextDim,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (compatible) {
                Text(text = "›", color = RrrCyan, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            text = mode.description(device),
            color = RrrTextDim,
            fontSize = 12.sp,
        )
        if (result is CompatibilityResult.Incompatible) {
            Spacer(Modifier.height(5.dp))
            Text(text = result.message, color = RrrRed, fontSize = 12.sp)
        }
    }
}
