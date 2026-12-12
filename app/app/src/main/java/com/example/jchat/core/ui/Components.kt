package com.example.jchat.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ContactAvatar(initials: String, color: Long, modifier: Modifier = Modifier, size: Int = 52, online: Boolean = false) {
    val darkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val avatarBackground = if (darkSurface) {
        Color(color).copy(alpha = 0.28f).compositeOver(MaterialTheme.colorScheme.surfaceContainerHigh)
    } else {
        Color(color)
    }
    Box(modifier.size(size.dp)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(avatarBackground), contentAlignment = Alignment.Center) {
            Text(initials, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        }
        if (online) Box(Modifier.size(13.dp).align(Alignment.BottomEnd).clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(2.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface))
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        trailing?.invoke(this)
    }
}

@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    OutlinedTextField(
        value,
        onValueChange,
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        placeholder = { Text(placeholder) },
        leadingIcon = { MaterialSymbol("search") },
        singleLine = true,
        shape = MaterialTheme.shapes.large
    )
}

@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), Modifier.padding(start = 22.dp, top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
}

@Composable
fun EmptyState(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        MaterialSymbol("auto_awesome", size = 40.sp, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp)); Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
