package com.rrr.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.ui.components.NeonKey
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim

@Composable
fun BackHeader(title: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NeonKey(
            label = "←",
            modifier = Modifier.size(38.dp),
            shape = RoundedCornerShape(50),
            fontSize = 16.sp,
            onPress = onBack,
        )
        Text(text = title, color = RrrText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun StepLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = RrrCyan,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        modifier = modifier,
    )
}

@Composable
fun Tag(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Text(
        text = text,
        color = RrrText,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier
            .clip(shape)
            .background(RrrSurface)
            .border(1.dp, RrrBorder, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
fun InfoBox(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RrrCyan.copy(alpha = 0.07f))
            .border(1.dp, RrrCyan.copy(alpha = 0.35f), shape)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(text = text, color = RrrText.copy(alpha = 0.9f), fontSize = 12.sp)
    }
}

@Composable
fun HintText(text: String, modifier: Modifier = Modifier) {
    Text(text = text, color = RrrTextDim, fontSize = 12.sp, modifier = modifier)
}
