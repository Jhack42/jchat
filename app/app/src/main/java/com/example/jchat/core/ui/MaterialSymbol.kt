package com.example.jchat.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.example.jchat.R

private val SymbolsRounded = FontFamily(Font(R.font.material_symbols_rounded))

@Composable
fun MaterialSymbol(
    name: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 24.sp,
    color: Color = MaterialTheme.colorScheme.onSurface
) {
    Text(
        text = name,
        modifier = modifier,
        style = TextStyle(
            fontFamily = SymbolsRounded,
            fontSize = size,
            lineHeight = size,
            fontWeight = FontWeight.Normal,
            fontFeatureSettings = "'liga' 1",
            color = color
        ),
        maxLines = 1
    )
}
