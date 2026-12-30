/*
 * The memory screen: what is stored, and the three ways to take it back.
 *
 * One screen, because the promise is one promise: he can see what the app remembers and remove it.
 * The list is his own words, a note at a time; the people section is "everything about X"; the wipe
 * empties the store and says what it removed rather than reassuring him.
 *
 * The numbers shown after a delete come from the store, not from what the screen expected to happen,
 * which is the difference between a screen that reports and a screen that claims.
 */
package io.shubham0204.smollmandroid.ui.screens.memory

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Shield
import compose.icons.feathericons.Trash2
import io.shubham0204.smollmandroid.data.BackupFiles
import io.shubham0204.smollmandroid.data.PendingRestore
import io.shubham0204.smollmandroid.memory.MemoryBridge
import io.shubham0204.smollmandroid.ui.components.AppBarTitleText
import io.shubham0204.smollmandroid.ui.theme.SmolLMAndroidTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import org.koin.android.annotation.KoinViewModel
import org.koin.android.ext.android.inject

/**
 * The screen's state, filled from the store on every change.
 *
 * Everything here is a copy of what the store answered. Nothing is optimistically removed from the
 * list: if a delete fails, the note is still on screen, which is the honest outcome.
 */
data class MemoryScreenState(
    val notes: List<Pair<Long, String>> = emptyList(),
    val people: List<String> = emptyList(),
    val message: String? = null,
    val busy: Boolean = true,
)

@KoinViewModel
class MemoryViewModel : ViewModel() {

    private val _state = MutableStateFlow(MemoryScreenState())
    val state: StateFlow<MemoryScreenState> = _state

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                MemoryScreenState(
                    notes = MemoryBridge.notes(),
                    people = MemoryBridge.peopleWithMemories(),
                    busy = false,
                )
            }
            _state.value = loaded.copy(message = _state.value.message)
        }
    }

    /** Set before the first load finishes, so a restore outcome is not wiped by it. */
    fun announce(text: String?) {
        if (text != null) _state.value = _state.value.copy(message = text)
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) { MemoryBridge.deleteNote(id) }
            reload(if (removed) "اتمسحت." else "مش موجودة، يمكن اتمسحت قبل كده.")
        }
    }

    fun deleteEverythingAbout(person: String) {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) { MemoryBridge.deleteEverythingAbout(person) }
            reload("اتمسح كل حاجة عن $person: $removed.")
        }
    }

    /**
     * Write one backup container to a file the user picked.
     *
     * The logical snapshot comes from the memory package; the container adds both SQLite files and
     * the manifest. The file is built in the cache first and only then copied to the destination, so
     * a failure halfway leaves no half-written backup where the user asked for one.
     */
    fun exportTo(context: android.content.Context, uri: Uri) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val logical = MemoryBridge.exportBackup(appSnapshot = "")
                    val tmp = File(context.cacheDir, "sanad-backup.zip")
                    // Which build made this file, so a bad container can be traced back to one.
                    @Suppress("DEPRECATION")
                    val info = context.packageManager.getPackageInfo(context.packageName, 0)
                    val manifest = BackupFiles.backup(
                        context = context,
                        out = tmp,
                        logicalJson = logical,
                        // versionCode, not longVersionCode: minSdk is 26 and longVersionCode only
                        // exists from 28, where calling it would throw on an older phone.
                        versionCode = info.versionCode,
                        versionName = info.versionName ?: "",
                    )
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        tmp.inputStream().use { it.copyTo(out) }
                    } ?: return@withContext "مقدرتش أكتب الملف في المكان اللي اخترته."
                    tmp.delete()
                    val rows = manifest.databases.sumOf { it.tables.values.sum() }
                    "النسخة اتحفظت: ${manifest.databases.size} قواعد، $rows صف."
                } catch (e: Exception) {
                    "مقدرتش أحفظ النسخة: ${e.message}"
                }
            }
            reload(message)
        }
    }

    /**
     * Take the picked backup and stop. The files cannot be swapped while the app has them open, so
     * this copies the zip into the app's own storage and says plainly that the restore happens at
     * the next launch - not that it happened.
     */
    fun stageRestore(context: android.content.Context, uri: Uri) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    // stage() checks the file itself: a photo, or a backup from a newer build, is
                    // refused here with its reason instead of being accepted and refused on the
                    // next launch.
                    val problem = context.contentResolver.openInputStream(uri)?.use { input ->
                        PendingRestore.stage(context, input)
                    } ?: "مقدرتش أفتح الملف ده. مغيرتش حاجة."
                    problem ?: (
                        "النسخة اتقبلت. هتترجع أول ما تقفل التطبيق وتفتحه تاني — مش دلوقتي، " +
                            "عشان قواعد البيانات مفتوحة."
                        )
                } catch (e: Exception) {
                    "مقدرتش أقرا الملف ده: ${e.message}. مغيرتش حاجة."
                }
            }
            reload(message)
        }
    }

    fun wipe() {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) { MemoryBridge.wipe() }
            val total = removed.values.sum()
            reload(if (total == 0) "مفيش حاجة تتمسح." else "اتمسح كل حاجة: $total.")
        }
    }

    private suspend fun reload(message: String) {
        val loaded = withContext(Dispatchers.IO) {
            MemoryScreenState(
                notes = MemoryBridge.notes(),
                people = MemoryBridge.peopleWithMemories(),
                busy = false,
            )
        }
        _state.value = loaded.copy(message = message)
    }
}

class MemoryActivity : ComponentActivity() {
    private val viewModel: MemoryViewModel by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The restore itself ran in Application.onCreate, before Room opened. What it did is shown
        // here, in the store's own words, rather than assumed.
        viewModel.announce(PendingRestore.takeOutcome(this))
        setContent {
            SmolLMAndroidTheme {
                MemoryScreen(viewModel) { finish() }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoryScreen(viewModel: MemoryViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsState()
    var confirmWipe by remember { mutableStateOf(false) }
    var confirmPerson by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { AppBarTitleText("الذاكرة") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(FeatherIcons.ArrowLeft, contentDescription = "رجوع")
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            state.message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
            }
            if (state.busy) {
                Text("بقرأ الذاكرة…", style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            if (state.notes.isEmpty() && state.people.isEmpty()) {
                Text(
                    "مفيش حاجة متسجلة. كل اللي بتقوله بيتسجل هنا، وبيتقفل معاك على التليفون.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
            }
            if (state.people.isNotEmpty()) {
                Text("ناس", style = MaterialTheme.typography.titleSmall)
                for (person in state.people) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(person, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { confirmPerson = person }) {
                            Text("امسح كل حاجة عنه")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Text("اللي متسجل", style = MaterialTheme.typography.titleSmall)
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(state.notes) { note ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            note.second,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { viewModel.deleteNote(note.first) }) {
                            Icon(FeatherIcons.Trash2, contentDescription = "امسح")
                        }
                    }
                }
            }
            val context = LocalContext.current
            val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri != null) viewModel.exportTo(context, uri)
            }
            OutlinedButton(
                onClick = { saveBackup.launch("sanad-backup.zip") },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Text("احفظ نسخة على التليفون")
            }
            val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) viewModel.stageRestore(context, uri)
            }
            OutlinedButton(
                onClick = { openBackup.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Text("استرجع من نسخة")
            }
            OutlinedButton(
                onClick = { confirmWipe = true },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            ) {
                Icon(FeatherIcons.Shield, contentDescription = null)
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text("امسح كل حاجة")
            }
        }
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("تمسح كل حاجة؟") },
            text = { Text("هيمسح كل اللي الذاكرة فاكراه: ${state.notes.size} ملاحظة و${state.people.size} حد. مش هيترجع.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmWipe = false
                    viewModel.wipe()
                }) { Text("امسح") }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) { Text("لا") }
            },
        )
    }

    confirmPerson?.let { person ->
        AlertDialog(
            onDismissRequest = { confirmPerson = null },
            title = { Text("تمسح كل حاجة عن $person؟") },
            text = { Text("هيمسح كل جملة وكل حقيقة عن $person. الباقي بيفضل زي ما هو.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmPerson = null
                    viewModel.deleteEverythingAbout(person)
                }) { Text("امسح") }
            },
            dismissButton = {
                TextButton(onClick = { confirmPerson = null }) { Text("لا") }
            },
        )
    }
}
