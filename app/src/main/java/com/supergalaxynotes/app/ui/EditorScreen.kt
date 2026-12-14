package com.supergalaxynotes.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.HighlightAlt
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.supergalaxynotes.app.data.AppViewModel
import com.supergalaxynotes.app.data.OpenNotebook
import com.supergalaxynotes.app.data.ToolKind
import com.supergalaxynotes.app.data.ToolState
import com.supergalaxynotes.ink.android.InkCanvasView
import com.supergalaxynotes.ink.android.InkEditorView
import com.supergalaxynotes.ink.core.BrushType

@Composable
fun EditorScreen(tab: OpenNotebook, vm: AppViewModel, onExport: () -> Unit) {
    val tools = vm.tools
    var pageIndex by remember(tab) { mutableIntStateOf(0) }
    var pageCount by remember(tab) { mutableIntStateOf(tab.notebook.pages.size) }
    var selectionCount by remember(tab) { mutableIntStateOf(0) }
    val editorRef = remember(tab) { mutableStateOf<InkEditorView?>(null) }

    Column(Modifier.fillMaxSize()) {
        EditorToolbar(
            tab = tab, version = tab.version, vm = vm, tools = tools,
            onAddPage = { vm.addPage(tab, pageIndex); editorRef.value?.canvas?.let { c -> c.post { c.scrollToPage(pageIndex + 1) } } },
            onDeletePage = { vm.deletePage(tab, pageIndex) },
            onFit = { editorRef.value?.canvas?.fitWidth() },
            onExport = onExport,
        )
        HorizontalDivider(color = Color(0xFFDDE1E7))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(tab.notebook.id) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        InkEditorView(ctx).also { view ->
                            view.canvas.setDocument(tab.notebook, tab.history, tab.pdf)
                            tab.viewState?.let { view.canvas.restoreViewState(it) }
                            view.canvas.listener = object : InkCanvasView.Listener {
                                override fun onPageChanged(index: Int, count: Int) { pageIndex = index; pageCount = count }
                                override fun onSelectionChanged(count: Int) { selectionCount = count }
                                override fun onStylusDetected() {
                                    if (tools.fingerDraws && !vm.autoPenModeApplied) {
                                        vm.autoPenModeApplied = true
                                        tools.fingerDraws = false; tools.save()
                                        vm.message = "S Pen を検出しました：ペンで書き、指でスクロール／ズームします"
                                    }
                                }
                            }
                            editorRef.value = view
                        }
                    },
                    update = { view ->
                        view.canvas.tool = tools.inkTool
                        view.canvas.fingerDraws = tools.fingerDraws
                        view.canvas.sideButtonErases = tools.sideButtonErases
                    },
                )
                DisposableEffect(Unit) {
                    onDispose { editorRef.value?.let { tab.viewState = it.canvas.viewState() } }
                }
            }
            // page indicator
            Surface(
                shape = RoundedCornerShape(16.dp), color = Color(0xCC1F2937),
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) {
                Text("${pageIndex + 1} / $pageCount", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
            if (selectionCount > 0) {
                SelectionBar(
                    count = selectionCount,
                    onDelete = { editorRef.value?.canvas?.deleteSelection() },
                    onDuplicate = { editorRef.value?.canvas?.duplicateSelection() },
                    onColor = { c -> editorRef.value?.canvas?.recolorSelection(c) },
                    onClose = { editorRef.value?.canvas?.clearSelection() },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun EditorToolbar(
    tab: OpenNotebook,
    /** Edit counter: forces recomposition so undo/redo enabled state stays current. */
    version: Int,
    vm: AppViewModel,
    tools: ToolState,
    onAddPage: () -> Unit,
    onDeletePage: () -> Unit,
    onFit: () -> Unit,
    onExport: () -> Unit,
) {
    var popup by remember { mutableStateOf<ToolKind?>(null) }
    var menu by remember { mutableStateOf(false) }
    val canUndo = remember(tab, version) { tab.history.canUndo }
    val canRedo = remember(tab, version) { tab.history.canRedo }
    fun pick(k: ToolKind) {
        if (tools.kind == k && k != ToolKind.LASSO) popup = k else { tools.kind = k; tools.save() }
    }
    Row(Modifier.fillMaxWidth().height(52.dp).background(Color(0xFFF7F8FA)), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { tab.history.undo() }, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "元に戻す") }
            IconButton(onClick = { tab.history.redo() }, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "やり直す") }
            VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp))
            Box {
                ToolButton(Icons.Filled.Create, "ペン", tools.kind == ToolKind.PEN, tools.penColor) { pick(ToolKind.PEN) }
                DropdownMenu(expanded = popup == ToolKind.PEN, onDismissRequest = { popup = null }) { PenSettings(tools) }
            }
            Box {
                ToolButton(Icons.Filled.BorderColor, "蛍光ペン", tools.kind == ToolKind.HIGHLIGHTER, tools.highlighterColor or (0xFF shl 24)) { pick(ToolKind.HIGHLIGHTER) }
                DropdownMenu(expanded = popup == ToolKind.HIGHLIGHTER, onDismissRequest = { popup = null }) { HighlighterSettings(tools) }
            }
            Box {
                ToolButton(Icons.Filled.CleaningServices, "消しゴム", tools.kind == ToolKind.ERASER, null) { pick(ToolKind.ERASER) }
                DropdownMenu(expanded = popup == ToolKind.ERASER, onDismissRequest = { popup = null }) { EraserSettings(tools) }
            }
            ToolButton(Icons.Filled.HighlightAlt, "投げ縄", tools.kind == ToolKind.LASSO, null) { pick(ToolKind.LASSO) }
            VerticalDivider(Modifier.height(28.dp).padding(horizontal = 6.dp))
            when (tools.kind) {
                ToolKind.PEN -> {
                    ToolState.PEN_COLORS.take(6).forEach { c -> ColorDot(c, tools.penColor == c) { tools.penColor = c; tools.save() } }
                    Spacer(Modifier.width(6.dp))
                    floatArrayOf(1.4f, 2.2f, 3.4f).forEach { s -> SizeDot(s, tools.penSize == s) { tools.penSize = s; tools.save() } }
                }
                ToolKind.HIGHLIGHTER -> {
                    ToolState.HIGHLIGHTER_COLORS.forEach { c -> ColorDot(c, tools.highlighterColor == c) { tools.highlighterColor = c; tools.save() } }
                }
                ToolKind.ERASER -> {
                    FilterChip(selected = tools.eraserPartial, onClick = { tools.eraserPartial = true; tools.save() }, label = { Text("部分") })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected = !tools.eraserPartial, onClick = { tools.eraserPartial = false; tools.save() }, label = { Text("ストローク") })
                }
                ToolKind.LASSO -> Text("囲んで選択 → ドラッグで移動・右下で拡大縮小", style = MaterialTheme.typography.bodySmall, color = Color(0xFF6B7280))
            }
        }
        IconButton(onClick = { tools.fingerDraws = !tools.fingerDraws; tools.save() }) {
            Icon(Icons.Filled.TouchApp, if (tools.fingerDraws) "指で描画: オン" else "指で描画: オフ",
                tint = if (tools.fingerDraws) Color(0xFF2F6FED) else Color(0xFF9CA3AF))
        }
        IconButton(onClick = onAddPage) { Icon(Icons.Filled.PostAdd, "ページを追加") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "その他") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("PDF に書き出す（ベクター）") }, onClick = { menu = false; onExport() })
                DropdownMenuItem(text = { Text("幅に合わせる") }, onClick = { menu = false; onFit() })
                DropdownMenuItem(text = { Text("このページを削除") }, onClick = { menu = false; onDeletePage() },
                    enabled = tab.notebook.pages.size > 1)
                DropdownMenuItem(
                    text = { Text("S Pen ボタンで消しゴム") },
                    trailingIcon = { Switch(checked = tools.sideButtonErases, onCheckedChange = null) },
                    onClick = { tools.sideButtonErases = !tools.sideButtonErases; tools.save() },
                )
                DropdownMenuItem(
                    text = { Text("指で描画") },
                    trailingIcon = { Switch(checked = tools.fingerDraws, onCheckedChange = null) },
                    onClick = { tools.fingerDraws = !tools.fingerDraws; tools.save() },
                )
            }
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean, tint: Int?, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 2.dp).size(42.dp).clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFFDCE6FD) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = if (tint != null) Color(tint) else Color(0xFF374151))
    }
}

@Composable
private fun ColorDot(argb: Int, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 3.dp).size(28.dp).clip(CircleShape)
            .border(if (selected) 2.dp else 1.dp, if (selected) Color(0xFF2F6FED) else Color(0x33000000), CircleShape)
            .padding(3.dp).clip(CircleShape).background(Color(argb or (0xFF shl 24)))
            .clickable(onClick = onClick),
    )
}

@Composable
private fun SizeDot(size: Float, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 2.dp).size(30.dp).clip(CircleShape)
            .background(if (selected) Color(0xFFDCE6FD) else Color.Transparent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size((size * 3f).dp).clip(CircleShape).background(Color(0xFF374151)))
    }
}

@Composable
private fun PenSettings(tools: ToolState) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(300.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("ペンの種類", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(BrushType.FOUNTAIN to "万年筆", BrushType.PEN to "ボールペン", BrushType.PENCIL to "鉛筆").forEach { (t, l) ->
                FilterChip(selected = tools.penType == t, onClick = {
                    tools.penType = t
                    // pencil looks better slightly translucent
                    tools.penColor = if (t == BrushType.PENCIL) (tools.penColor and 0xFFFFFF) or (0xE6 shl 24) else tools.penColor or (0xFF shl 24)
                    tools.save()
                }, label = { Text(l) })
            }
        }
        Text("色", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            ToolState.PEN_COLORS.forEach { c ->
                val alpha = if (tools.penType == BrushType.PENCIL) 0xE6 else 0xFF
                val v = (c and 0xFFFFFF) or (alpha shl 24)
                ColorDot(c, tools.penColor and 0xFFFFFF == c and 0xFFFFFF) { tools.penColor = v; tools.save() }
            }
        }
        Text("太さ  %.1f pt".format(tools.penSize), style = MaterialTheme.typography.labelLarge)
        Slider(value = tools.penSize, onValueChange = { tools.penSize = it }, onValueChangeFinished = { tools.save() }, valueRange = 0.4f..8f)
    }
}

@Composable
private fun HighlighterSettings(tools: ToolState) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(280.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("色", style = MaterialTheme.typography.labelLarge)
        Row { ToolState.HIGHLIGHTER_COLORS.forEach { c -> ColorDot(c, tools.highlighterColor == c) { tools.highlighterColor = c; tools.save() } } }
        Text("太さ  %.0f pt".format(tools.highlighterSize), style = MaterialTheme.typography.labelLarge)
        Slider(value = tools.highlighterSize, onValueChange = { tools.highlighterSize = it }, onValueChangeFinished = { tools.save() }, valueRange = 4f..30f)
    }
}

@Composable
private fun EraserSettings(tools: ToolState) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(260.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = tools.eraserPartial, onClick = { tools.eraserPartial = true; tools.save() }, label = { Text("部分消しゴム") })
            FilterChip(selected = !tools.eraserPartial, onClick = { tools.eraserPartial = false; tools.save() }, label = { Text("ストローク消し") })
        }
        Text("大きさ", style = MaterialTheme.typography.labelLarge)
        Slider(value = tools.eraserSize, onValueChange = { tools.eraserSize = it }, onValueChangeFinished = { tools.save() }, valueRange = 4f..40f)
    }
}

@Composable
private fun SelectionBar(count: Int, onDelete: () -> Unit, onDuplicate: () -> Unit, onColor: (Int) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(24.dp), shadowElevation = 6.dp, color = Color.White, modifier = modifier) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${count}個を選択", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp))
            IconButton(onClick = onDuplicate) { Icon(Icons.Filled.ContentCopy, "複製") }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "削除") }
            ToolState.PEN_COLORS.take(5).forEach { c -> ColorDot(c, false) { onColor(c) } }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "選択解除") }
        }
    }
}
