package com.supergalaxynotes.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supergalaxynotes.app.data.LibraryItem
import com.supergalaxynotes.app.data.Thumbnails
import com.supergalaxynotes.ink.core.PaperSize
import com.supergalaxynotes.ink.core.TemplateKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryScreen(
    items: List<LibraryItem>,
    onOpen: (LibraryItem) -> Unit,
    onNew: () -> Unit,
    onImport: () -> Unit,
    onRename: (LibraryItem, String) -> Unit,
    onDelete: (LibraryItem) -> Unit,
    onExport: (LibraryItem) -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Color(0xFFF7F8FA))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("ノート", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = onImport) {
                Icon(Icons.Filled.PictureAsPdf, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("PDF を読み込む")
            }
            Spacer(Modifier.size(8.dp))
            Button(onClick = onNew) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("新規ノート")
            }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("「新規ノート」か「PDF を読み込む」から始めましょう", color = Color(0xFF6B7280))
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            items(items, key = { it.id }) { item -> NotebookCard(item, onOpen, onRename, onDelete, onExport) }
        }
    }
}

@Composable
private fun NotebookCard(
    item: LibraryItem,
    onOpen: (LibraryItem) -> Unit,
    onRename: (LibraryItem, String) -> Unit,
    onDelete: (LibraryItem) -> Unit,
    onExport: (LibraryItem) -> Unit,
) {
    val thumb by produceState<Bitmap?>(null, item.id, item.modifiedAt) {
        value = withContext(Dispatchers.IO) { Thumbnails.load(item.dir) }
    }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Column(Modifier.clickable { onOpen(item) }) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.74f).clip(RoundedCornerShape(8.dp)).background(Color.White)
                .border(1.dp, Color(0xFFDDE1E7), RoundedCornerShape(8.dp)),
        ) {
            thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
            if (item.isPdf) {
                Icon(Icons.Filled.PictureAsPdf, null, tint = Color(0xFFD32F2F), modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.modifiedAt)) + " · ${item.pageCount}ページ",
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFF6B7280), maxLines = 1,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "メニュー") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("名前を変更") }, onClick = { menu = false; renaming = true })
                    DropdownMenuItem(text = { Text("PDF に書き出す（ベクター）") }, onClick = { menu = false; onExport(item) })
                    DropdownMenuItem(text = { Text("削除", color = Color(0xFFD32F2F)) }, onClick = { menu = false; confirmDelete = true })
                }
            }
        }
    }
    if (renaming) {
        var text by remember { mutableStateOf(item.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("名前を変更") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { renaming = false; onRename(item, text) }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("キャンセル") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("「${item.title}」を削除しますか？") },
            text = { Text("この操作は取り消せません。") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(item) }) { Text("削除", color = Color(0xFFD32F2F)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("キャンセル") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewNotebookDialog(onDismiss: () -> Unit, onCreate: (String, PaperSize, TemplateKind) -> Unit) {
    var title by remember { mutableStateOf("") }
    var paper by remember { mutableStateOf(PaperSize.A4) }
    var template by remember { mutableStateOf(TemplateKind.RULED) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新しいノート") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    title, { title = it }, label = { Text("タイトル") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Text("用紙", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PaperSize.entries.forEach { p -> FilterChip(selected = paper == p, onClick = { paper = p }, label = { Text(p.label) }) }
                }
                Text("テンプレート", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TemplateKind.entries.forEach { k -> FilterChip(selected = template == k, onClick = { template = k }, label = { Text(templateLabel(k)) }) }
                }
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(title, paper, template) }) { Text("作成") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

fun templateLabel(k: TemplateKind) = when (k) {
    TemplateKind.BLANK -> "無地"
    TemplateKind.RULED -> "罫線"
    TemplateKind.GRID -> "方眼"
    TemplateKind.DOTTED -> "ドット"
    TemplateKind.CORNELL -> "コーネル"
}
