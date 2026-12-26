package com.myclivebot.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myclivebot.R

private val NavigationBackground = Color(0xFF000000)
private val NavigationBorder = Color(0xFF222222)
private val NavigationInactive = Color(0xFF8E8E93)

@Composable
fun FloatingBottomNavigationBar(
    selectedHome: Boolean,
    selectedDjMusic: Boolean,
    selectedSoundEffects: Boolean,
    selectedSettings: Boolean,
    onHomeClick: () -> Unit,
    onDjMusicClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onSoundEffectsClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .drawBehind {
                drawLine(
                    color = NavigationBorder,
                    start = Offset(0f, 0f),
                    end = Offset(size.width, 0f),
                    strokeWidth = 1.dp.toPx()
                )
            },
        shape = RectangleShape,
        color = NavigationBackground,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedHome,
                label = "Inicio",
                iconRes = R.drawable.nav_home,
                onClick = onHomeClick
            )
            BottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedDjMusic,
                label = "Música",
                iconRes = R.drawable.nav_music,
                onClick = onDjMusicClick
            )
            BottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedSoundEffects,
                label = "Sonidos",
                iconRes = R.drawable.nav_sounds,
                onClick = onSoundEffectsClick
            )
            BottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedSettings,
                label = "Ajustes",
                iconRes = R.drawable.nav_settings,
                onClick = onSettingsClick
            )
        }
    }
}

@Composable
private fun BottomNavigationItem(
    modifier: Modifier = Modifier,
    selected: Boolean,
    label: String,
    iconRes: Int,
    onClick: () -> Unit
) {
    val iconAndLabelColor = if (selected) Color.White else NavigationInactive
    val iconColor = if (selected) Color.Black else NavigationInactive

    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 56.dp, height = 28.dp)
                .clip(CircleShape)
                .background(if (selected) Color.White else Color.Transparent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = label,
                tint = iconColor,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = label,
            color = iconAndLabelColor,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
    }
}
