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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.myclivebot.LocalAppThemeColors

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
    val appTheme = LocalAppThemeColors.current
    Surface(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
        shape = RectangleShape,
        color = Color(0xFF080808),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedHome,
                selectedColor = Color.Black,
                inactiveColor = appTheme.muted,
                label = "Inicio",
                icon = { Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(20.dp)) },
                onClick = onHomeClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedDjMusic,
                selectedColor = Color.Black,
                inactiveColor = appTheme.muted,
                label = "Música",
                icon = { Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.size(20.dp)) },
                onClick = onDjMusicClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedSoundEffects,
                selectedColor = Color.Black,
                inactiveColor = appTheme.muted,
                label = "Sonidos",
                icon = { Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(20.dp)) },
                onClick = onSoundEffectsClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedSettings,
                selectedColor = Color.Black,
                inactiveColor = appTheme.muted,
                label = "Ajustes",
                icon = { Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(20.dp)) },
                onClick = onSettingsClick
            )
        }
    }
}

@Composable
private fun FloatingBottomNavigationItem(
    modifier: Modifier = Modifier,
    selected: Boolean,
    selectedColor: Color,
    inactiveColor: Color,
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val itemColor = if (selected) selectedColor else inactiveColor
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompositionLocalProvider(LocalContentColor provides itemColor) { icon() }
                Text(
                    text = label,
                    color = itemColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                CompositionLocalProvider(LocalContentColor provides itemColor) { icon() }
                Text(
                    text = label,
                    color = itemColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
