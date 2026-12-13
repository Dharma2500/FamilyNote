package com.dharma2500.familynote

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private data class Note(
    val id: String,
    val title: String,
    val body: String,
    val updatedAt: Long,
    val owner: String,
    val shared: Boolean,
    val deleted: Boolean = false
) {
    fun json() = JSONObject().apply {
        put("id", id); put("title", title); put("body", body)
        put("updatedAt", updatedAt); put("owner", owner)
        put("shared", shared); put("deleted", deleted)
    }

    fun map() = mapOf(
        "id" to id, "title" to title, "body" to body,
        "updatedAt" to updatedAt, "owner" to owner,
        "shared" to shared, "deleted" to deleted
    )

    companion object {
        fun from(json: JSONObject) = Note(
            id = json.optString("id"),
            title = json.optString("title"),
            body = json.optString("body"),
            updatedAt = json.optLong("updatedAt"),
            owner = json.optString("owner"),
            shared = json.optBoolean("shared"),
            deleted = json.optBoolean("deleted")
        )
        fun from(snapshot: DataSnapshot) = Note(
            id = snapshot.child("id").getValue(String::class.java) ?: snapshot.key.orEmpty(),
            title = snapshot.child("title").getValue(String::class.java).orEmpty(),
            body = snapshot.child("body").getValue(String::class.java).orEmpty(),
            updatedAt = snapshot.child("updatedAt").getValue(Long::class.java) ?: 0L,
            owner = snapshot.child("owner").getValue(String::class.java).orEmpty(),
            shared = true,
            deleted = snapshot.child("deleted").getValue(Boolean::class.java) ?: false
        )
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { FamilyNoteApp() }
    }
}

private val Ink = Color(0xFF20252B)
private val Muted = Color(0xFF77818A)
private val Accent = Color(0xFF587B72)
private val Paper = Color(0xFFF6F7F4)
private val CardWhite = Color(0xFFFFFFFF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FamilyNoteApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("familynote", Context.MODE_PRIVATE) }
    var notes by remember { mutableStateOf(loadNotes(prefs)) }
    val latestNotes by rememberUpdatedState(notes)
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var editor by remember { mutableStateOf<Note?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var syncStatus by remember { mutableStateOf("Локально") }
    var firebaseUser by remember { mutableStateOf("") }
    var database by remember { mutableStateOf<FirebaseDatabase?>(null) }
    var pairCode by remember { mutableStateOf(prefs.getString("pairCode", "").orEmpty()) }
    var listener by remember { mutableStateOf<ValueEventListener?>(null) }

    fun persist(updated: List<Note>) {
        notes = updated
        saveNotes(prefs, updated)
    }

    fun push(note: Note) {
        if (!note.shared) return
        val db = database ?: return
        val code = pairCode.trim()
        if (code.isBlank()) return
        db.getReference("pairs").child(code).child("notes").child(note.id)
            .setValue(note.map())
            .addOnSuccessListener { syncStatus = "Синхронизировано" }
            .addOnFailureListener { syncStatus = "Нет связи" }
    }

    fun connect() {
        val apiKey = prefs.getString("apiKey", "").orEmpty()
        val appId = prefs.getString("appId", "").orEmpty()
        val projectId = prefs.getString("projectId", "").orEmpty()
        val dbUrl = prefs.getString("databaseUrl", "").orEmpty()
        val code = pairCode.trim()
        if (apiKey.isBlank() || appId.isBlank() || projectId.isBlank() || dbUrl.isBlank() || code.isBlank()) {
            syncStatus = "Нужны настройки подключения"
            return
        }
        try {
            val app = FirebaseApp.getApps(context).firstOrNull()
                ?: FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                    .setApiKey(apiKey).setApplicationId(appId).setProjectId(projectId)
                    .setDatabaseUrl(dbUrl).build())
            val auth = FirebaseAuth.getInstance(app)
            syncStatus = "Подключение…"
            auth.signInAnonymously().addOnSuccessListener { result ->
                firebaseUser = result.user?.uid.orEmpty()
                val db = FirebaseDatabase.getInstance(app, dbUrl)
                database = db
                val ref = db.getReference("pairs").child(code).child("notes")
                listener?.let { ref.removeEventListener(it) }
                val newListener = object : ValueEventListener {
                    override fun onCancelled(error: DatabaseError) { syncStatus = "Ошибка синхронизации" }
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val current = latestNotes.associateBy { it.id }.toMutableMap()
                        val toUpload = mutableListOf<Note>()
                        snapshot.children.forEach { child ->
                            val remote = Note.from(child)
                            val local = current[remote.id]
                            if (local == null || remote.updatedAt > local.updatedAt) {
                                current[remote.id] = remote
                            } else if (local.updatedAt > remote.updatedAt) {
                                toUpload.add(local)
                            }
                        }
                        persist(current.values.toList())
                        toUpload.forEach { push(it) }
                        syncStatus = "Синхронизировано"
                    }
                }
                listener = newListener
                ref.addValueEventListener(newListener)
                notes.filter { it.shared }.forEach { local ->
                    db.getReference("pairs").child(code).child("notes").child(local.id)
                        .get().addOnSuccessListener { remote ->
                            val remoteTime = remote.child("updatedAt").getValue(Long::class.java) ?: 0L
                            if (local.updatedAt > remoteTime) push(local)
                        }
                }
            }.addOnFailureListener { syncStatus = "Не удалось подключиться" }
        } catch (_: Exception) {
            syncStatus = "Проверь настройки Firebase"
        }
    }

    LaunchedEffect(Unit) {
        if (pairCode.isNotBlank()) connect()
    }

    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Accent, onPrimary = Color.White, background = Paper,
            surface = Paper, onSurface = Ink, secondary = Muted
        )
    ) {
        if (showSettings) {
            SettingsScreen(
                prefs = prefs,
                currentCode = pairCode,
                status = syncStatus,
                onBack = { showSettings = false },
                onCodeChange = { pairCode = it; prefs.edit().putString("pairCode", it).apply() },
                onCreateCode = {
                    val code = UUID.randomUUID().toString().replace("-", "")
                    pairCode = code
                    prefs.edit().putString("pairCode", code).apply()
                },
                onConnect = { connect() }
            )
        } else {
            Scaffold(
                containerColor = Paper,
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Text("FamilyNote", fontWeight = FontWeight.Bold)
                                Text(if (syncStatus == "Синхронизировано") "Вы вместе" else syncStatus,
                                    style = MaterialTheme.typography.labelSmall, color = Muted)
                            }
                        },
                        actions = {
                            IconButton(onClick = { showSettings = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "Настройки")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Paper)
                    )
                },
                floatingActionButton = {
                    FloatingActionButton(
                        onClick = { editor = null; showEditor = true },
                        containerColor = Accent, contentColor = Color.White
                    ) { Icon(Icons.Default.Add, contentDescription = "Новая запись") }
                },
                bottomBar = {
                    NavigationBar(containerColor = CardWhite) {
                        listOf("Все", "Личные", "Общие").forEachIndexed { index, label ->
                            NavigationBarItem(
                                selected = tab == index,
                                onClick = { tab = index },
                                icon = {
                                    Icon(
                                        when (index) {
                                            1 -> Icons.Default.Lock
                                            2 -> Icons.Default.FavoriteBorder
                                            else -> Icons.Default.Edit
                                        }, contentDescription = label
                                    )
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Найти запись") },
                        leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = CardWhite, focusedContainerColor = CardWhite,
                            unfocusedBorderColor = Color.Transparent, focusedBorderColor = Accent
                        )
                    )
                    Spacer(Modifier.height(16.dp))
                    val visible = notes.filter { !it.deleted }
                        .filter { when (tab) { 1 -> !it.shared; 2 -> it.shared; else -> true } }
                        .filter { query.isBlank() || it.title.contains(query, true) || it.body.contains(query, true) }
                        .sortedByDescending { it.updatedAt }
                    Text(
                        when (tab) { 1 -> "Личные записи"; 2 -> "Общие записи"; else -> "Ваши заметки" },
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(10.dp))
                    if (visible.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Пока здесь пусто", style = MaterialTheme.typography.titleMedium, color = Muted)
                                Text("Нажми +, чтобы добавить первую запись", color = Muted)
                            }
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(bottom = 90.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(visible, key = { it.id }) { note ->
                                NoteCard(note, onClick = { editor = note; showEditor = true })
                            }
                        }
                    }
                }
            }
        }

        if (showEditor) {
            NoteEditor(
                note = editor,
                onDismiss = { showEditor = false },
                onSave = { title, body, shared ->
                    val old = editor
                    val note = Note(
                        id = old?.id ?: UUID.randomUUID().toString(),
                        title = title.trim().ifBlank { "Без названия" },
                        body = body, updatedAt = System.currentTimeMillis(),
                        owner = old?.owner?.ifBlank { firebaseUser } ?: firebaseUser,
                        shared = shared, deleted = false
                    )
                    persist(notes.filterNot { it.id == note.id } + note)
                    if (note.shared) push(note)
                    else if (old?.shared == true) {
                        push(old.copy(updatedAt = note.updatedAt, deleted = true))
                    }
                    showEditor = false
                },
                onDelete = {
                    editor?.let { old ->
                        val deleted = old.copy(updatedAt = System.currentTimeMillis(), deleted = true)
                        persist(notes.filterNot { it.id == old.id } + deleted)
                        if (deleted.shared) push(deleted)
                    }
                    showEditor = false
                }
            )
        }
    }
}

@Composable
private fun NoteCard(note: Note, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        color = CardWhite, shape = RoundedCornerShape(18.dp), shadowElevation = 1.dp
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(note.title, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium)
                Text(if (note.shared) "ОБЩАЯ" else "ЛИЧНАЯ",
                    color = Accent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            if (note.body.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(note.body, maxLines = 3, color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun NoteEditor(
    note: Note?,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean) -> Unit,
    onDelete: () -> Unit
) {
    var title by remember(note?.id) { mutableStateOf(note?.title.orEmpty()) }
    var body by remember(note?.id) { mutableStateOf(note?.body.orEmpty()) }
    var shared by remember(note?.id) { mutableStateOf(note?.shared ?: false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (note == null) "Новая запись" else "Редактирование") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Заголовок") }, singleLine = true)
                OutlinedTextField(body, { body = it }, label = { Text("Текст") }, minLines = 4)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Общая запись", modifier = Modifier.weight(1f))
                    Switch(checked = shared, onCheckedChange = { shared = it })
                }
                Text(if (shared) "Её увидят оба пользователя" else "Её увидишь только ты",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(title, body, shared) }) { Text("Сохранить") } },
        dismissButton = {
            Row {
                if (note != null) TextButton(onClick = onDelete) { Text("Удалить", color = Color(0xFFB44F4F)) }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    prefs: android.content.SharedPreferences,
    currentCode: String,
    status: String,
    onBack: () -> Unit,
    onCodeChange: (String) -> Unit,
    onCreateCode: () -> Unit,
    onConnect: () -> Unit
) {
    val context = LocalContext.current
    var apiKey by remember { mutableStateOf(prefs.getString("apiKey", "").orEmpty()) }
    var appId by remember { mutableStateOf(prefs.getString("appId", "").orEmpty()) }
    var projectId by remember { mutableStateOf(prefs.getString("projectId", "").orEmpty()) }
    var databaseUrl by remember { mutableStateOf(prefs.getString("databaseUrl", "").orEmpty()) }
    var code by remember(currentCode) { mutableStateOf(currentCode) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Подключение") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } }
            )
        },
        containerColor = Paper
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Синхронизация Firebase", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Один раз настрой Firebase на обоих телефонах. Это бесплатная облачная связка, собственный сервер не нужен.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(apiKey, { apiKey = it }, label = { Text("Web API Key") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(appId, { appId = it }, label = { Text("App ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(projectId, { projectId = it }, label = { Text("Project ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(databaseUrl, { databaseUrl = it }, label = { Text("Realtime Database URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Button(
                onClick = {
                    prefs.edit().putString("apiKey", apiKey.trim()).putString("appId", appId.trim())
                        .putString("projectId", projectId.trim()).putString("databaseUrl", databaseUrl.trim()).apply()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Сохранить настройки Firebase") }
            HorizontalDivider()
            Text("Общая пара", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(code, { code = it; onCodeChange(it) }, label = { Text("Код пары") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCreateCode, modifier = Modifier.weight(1f)) { Text("Создать код") }
                OutlinedButton(
                    onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(code)) },
                    modifier = Modifier.weight(1f), enabled = code.isNotBlank()
                ) { Text("Копировать") }
            }
            Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) { Text("Подключиться и синхронизировать") }
            Text("Статус: $status", color = Accent, style = MaterialTheme.typography.bodySmall)
            Text("Важно: создай одну пару на первом телефоне, передай её код второму и введи тот же код. Личные записи не отправляются в облако.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun loadNotes(prefs: android.content.SharedPreferences): List<Note> {
    return try {
        val array = JSONArray(prefs.getString("notes", "[]"))
        (0 until array.length()).mapNotNull { index ->
            runCatching { Note.from(array.getJSONObject(index)) }.getOrNull()
        }
    } catch (_: Exception) { emptyList() }
}

private fun saveNotes(prefs: android.content.SharedPreferences, notes: List<Note>) {
    val array = JSONArray()
    notes.forEach { array.put(it.json()) }
    prefs.edit().putString("notes", array.toString()).apply()
}
