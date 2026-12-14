package com.supergalaxynotes.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import com.supergalaxynotes.app.data.AppViewModel
import com.supergalaxynotes.app.ui.EditorScreen
import com.supergalaxynotes.app.ui.LibraryScreen
import com.supergalaxynotes.app.ui.NewNotebookDialog
import com.supergalaxynotes.app.ui.TabStrip
import com.supergalaxynotes.ink.android.StylusSupport

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (StylusSupport.hasSPen(this) && !vm.autoPenModeApplied) {
            vm.autoPenModeApplied = true
            vm.tools.fingerDraws = false
            vm.tools.save()
        }
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF2F6FED), secondaryContainer = Color(0xFFDCE6FD))) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFFF7F8FA)) {
                    App(vm)
                }
            }
        }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) vm.importPdf(uri)
    }

    override fun onResume() {
        super.onResume()
        // Like Samsung Notes: run the panel at its highest refresh rate while writing.
        StylusSupport.requestMaxRefreshRate(this)
    }

    override fun onPause() {
        vm.saveAll()
        StylusSupport.releaseRefreshRate(this)
        super.onPause()
    }
}

@Composable
private fun App(vm: AppViewModel) {
    val context = LocalContext.current
    var showNew by remember { mutableStateOf(false) }
    var exportId by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importPdf(uri)
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) vm.exportPdf(id, uri)
    }
    fun export(id: String, title: String) { exportId = id; exportLauncher.launch("$title.pdf") }

    LaunchedEffect(vm.message) {
        vm.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); vm.message = null }
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            TabStrip(
                tabs = vm.tabs,
                active = vm.activeTab,
                onHome = { vm.select(-1) },
                onSelect = { vm.select(it) },
                onClose = { vm.closeTab(it) },
                onNew = { showNew = true },
            )
            val tab = vm.tabs.getOrNull(vm.activeTab)
            if (tab == null) {
                LaunchedEffect(Unit) { vm.refreshLibrary() }
                LibraryScreen(
                    items = vm.library,
                    onOpen = { vm.open(it.id) },
                    onNew = { showNew = true },
                    onImport = { importLauncher.launch(arrayOf("application/pdf")) },
                    onRename = { item, t -> vm.rename(item.id, t) },
                    onDelete = { vm.delete(it.id) },
                    onExport = { export(it.id, it.title) },
                )
            } else {
                EditorScreen(tab, vm, onExport = { export(tab.notebook.id, tab.title) })
            }
        }
        vm.busy?.let { msg ->
            Box(Modifier.fillMaxSize().background(Color(0x55000000)), contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(12.dp)) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Spacer(Modifier.size(14.dp))
                        Text(msg)
                    }
                }
            }
        }
    }
    if (showNew) {
        NewNotebookDialog(onDismiss = { showNew = false }) { title, paper, template ->
            showNew = false
            vm.createNotebook(title, paper, template)
        }
    }
}
