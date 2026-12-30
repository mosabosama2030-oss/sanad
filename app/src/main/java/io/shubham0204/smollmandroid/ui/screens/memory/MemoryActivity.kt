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

import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Shield
import compose.icons.feathericons.Trash2
import io.shubham0204.smollmandroid.memory.MemoryBridge
import io.shubham0204.smollmandroid.ui.components.AppBarTitleText
import io.shubham0204.smollmandroid.ui.theme.SmolLMAndroidTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
            _state.value = loaded
        }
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
