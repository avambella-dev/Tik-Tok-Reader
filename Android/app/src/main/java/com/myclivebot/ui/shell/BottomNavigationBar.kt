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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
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
    selectedSettings: Boolean,
    selectedPanel: Boolean,
    onHomeClick: () -> Unit,
    onDjMusicClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onPanelClick: () -> Unit,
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
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Home",
                icon = { Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(22.dp)) },
                onClick = onHomeClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedDjMusic,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "DJ Music",
                icon = { Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.size(22.dp)) },
                onClick = onDjMusicClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedSettings,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Settings",
                icon = { Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(22.dp)) },
                onClick = onSettingsClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedPanel,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Panel",
                icon = { Icon(Icons.Default.Dashboard, contentDescription = null, modifier = Modifier.size(21.dp)) },
                onClick = onPanelClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = false,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Sound Effects",
                icon = { Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(21.dp)) },
                onClick = onSoundEffectsClick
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
    indicatorColor: Color,
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val itemColor = if (selected) selectedColor else inactiveColor
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides itemColor) {
            icon()
        }
        Text(
            text = label,
            color = itemColor,
            fontSize = 9.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            lineHeight = 11.sp,
            maxLines = 1,
            softWrap = false
        )
        Box(
            modifier = Modifier
                .padding(top = 3.dp)
                .size(width = 16.dp, height = 2.5.dp)
                .clip(CircleShape)
                .background(if (selected) indicatorColor else Color.Transparent)
        )
    }
}
