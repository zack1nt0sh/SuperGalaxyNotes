package com.supergalaxynotes.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supergalaxynotes.app.data.OpenNotebook

/**
 * Browser-style tab strip: the library is the pinned "home" tab, every opened notebook gets its
 * own tab that keeps its scroll position / zoom while you switch (the missing Samsung Notes feature).
 */
@Composable
fun TabStrip(
    tabs: List<OpenNotebook>,
    active: Int,
    onHome: () -> Unit,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onNew: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(active, tabs.size) { if (active >= 0) listState.animateScrollToItem(active) }
    Row(
        Modifier.fillMaxWidth().height(44.dp).background(Color(0xFFE6E9EF)).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TabChip(selected = active < 0, onClick = onHome, modifier = Modifier.widthIn(min = 44.dp)) {
            Icon(Icons.Filled.GridView, contentDescription = "ライブラリ", Modifier.size(20.dp))
        }
        LazyRow(Modifier.weight(1f), state = listState, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(tabs, key = { _, t -> t.notebook.id }) { i, tab ->
                TabChip(selected = i == active, onClick = { onSelect(i) }, modifier = Modifier.widthIn(min = 120.dp, max = 220.dp)) {
                    Icon(
                        if (tab.pdf != null) Icons.Filled.PictureAsPdf else Icons.Filled.Description,
                        contentDescription = null, Modifier.size(16.dp),
                        tint = if (tab.pdf != null) Color(0xFFD32F2F) else Color(0xFF2F6FED),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(tab.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
                    Box(Modifier.size(28.dp).clip(RoundedCornerShape(14.dp)).clickable { onClose(i) }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Close, contentDescription = "タブを閉じる", Modifier.size(16.dp))
                    }
                }
            }
        }
        IconButton(onClick = onNew) { Icon(Icons.Filled.Add, contentDescription = "新しいノート") }
    }
}

@Composable
private fun TabChip(selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .padding(top = 6.dp)
            .height(38.dp)
            .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
            .background(if (selected) Color(0xFFF7F8FA) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}
