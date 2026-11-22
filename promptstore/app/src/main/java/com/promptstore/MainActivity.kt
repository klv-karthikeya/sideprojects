package com.promptstore

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

data class Prompt(val id: Long, val title: String, val body: String, val projects: List<String> = emptyList(), val context: String = "", val thumb: String = "")

/**
 * SQLite storage (Android's built-in SQLite, no ORM).
 *   prompts(id, title, body, context, thumb)   -- thumb = path of the cover image, "" if none
 *   projects(name)                      -- every project, even empty ones
 *   prompt_projects(prompt_id, project) -- the tags; deleted with their prompt
 */
// ponytail: queries run on the main thread; fine for a personal prompt list, move to Dispatchers.IO if it ever stutters.
class Db(private val ctx: Context) : SQLiteOpenHelper(ctx, "prompts.db", null, 2) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE prompts (id INTEGER PRIMARY KEY, title TEXT NOT NULL, body TEXT NOT NULL, context TEXT NOT NULL DEFAULT '', thumb TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE projects (name TEXT PRIMARY KEY COLLATE NOCASE)")
        db.execSQL(
            "CREATE TABLE prompt_projects (prompt_id INTEGER NOT NULL REFERENCES prompts(id) ON DELETE CASCADE, " +
                "project TEXT NOT NULL REFERENCES projects(name) ON DELETE CASCADE, PRIMARY KEY (prompt_id, project))"
        )
        importOldPrefs(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("ALTER TABLE prompts ADD COLUMN thumb TEXT NOT NULL DEFAULT ''")
    }

    /** One-time copy of data saved by earlier builds (JSON in SharedPreferences). The old prefs are left as a backup. */
    private fun importOldPrefs(db: SQLiteDatabase) {
        val prefs = ctx.getSharedPreferences("store", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("prompts", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val tags = o.optJSONArray("projects")?.let { a -> List(a.length()) { a.getString(it) } }
                ?: listOfNotNull(o.optString("project").ifEmpty { null })
            write(db, Prompt(o.getLong("id"), o.getString("title"), o.getString("body"), tags, o.optString("context")))
        }
        val projects = JSONArray(prefs.getString("projects", "[]"))
        for (i in 0 until projects.length()) addProject(db, projects.getString(i))
    }

    fun prompts(): List<Prompt> {
        val db = readableDatabase
        val tags = mutableMapOf<Long, MutableList<String>>()
        db.rawQuery("SELECT prompt_id, project FROM prompt_projects ORDER BY project COLLATE NOCASE", null).use { c ->
            while (c.moveToNext()) tags.getOrPut(c.getLong(0)) { mutableListOf() }.add(c.getString(1))
        }
        return db.rawQuery("SELECT id, title, body, context, thumb FROM prompts ORDER BY id DESC", null).use { c ->
            buildList {
                while (c.moveToNext()) add(Prompt(c.getLong(0), c.getString(1), c.getString(2), tags[c.getLong(0)].orEmpty(), c.getString(3), c.getString(4)))
            }
        }
    }

    fun projects(): List<String> = readableDatabase.rawQuery("SELECT name FROM projects ORDER BY name COLLATE NOCASE", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun save(p: Prompt) = writableDatabase.run {
        beginTransaction()
        try { write(this, p); setTransactionSuccessful() } finally { endTransaction() }
    }

    /** Many prompts and projects in one transaction (Import). */
    fun saveAll(ps: List<Prompt>, projects: List<String>) = writableDatabase.run {
        beginTransaction()
        try { projects.forEach { addProject(this, it) }; ps.forEach { write(this, it) }; setTransactionSuccessful() } finally { endTransaction() }
    }

    fun delete(id: Long) = writableDatabase.delete("prompts", "id = ?", arrayOf("$id"))

    fun addProject(name: String) = addProject(writableDatabase, name)

    /** Drops the project and untags its prompts; the prompts themselves stay. */
    fun deleteProject(name: String) = writableDatabase.run {
        beginTransaction()
        try {
            delete("prompt_projects", "project = ? COLLATE NOCASE", arrayOf(name))
            delete("projects", "name = ?", arrayOf(name))
            setTransactionSuccessful()
        } finally { endTransaction() }
    }

    private fun addProject(db: SQLiteDatabase, name: String) =
        db.insertWithOnConflict("projects", null, ContentValues().apply { put("name", name) }, SQLiteDatabase.CONFLICT_IGNORE)

    private fun write(db: SQLiteDatabase, p: Prompt) {
        val row = ContentValues().apply {
            put("id", p.id); put("title", p.title); put("body", p.body); put("context", p.context); put("thumb", p.thumb)
        }
        if (db.update("prompts", row, "id = ?", arrayOf("${p.id}")) == 0) db.insert("prompts", null, row)
        db.delete("prompt_projects", "prompt_id = ?", arrayOf("${p.id}"))
        p.projects.forEach { tag ->
            addProject(db, tag)
            db.insertWithOnConflict("prompt_projects", null,
                ContentValues().apply { put("prompt_id", p.id); put("project", tag) }, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }
}

// ---- Look: jet black + deep amber yellow + glass ----

val Yellow = Color(0xFFFFC400)
val Muted = Color(0xFF8A8A8A)
private val Danger = Color(0xFFFF6B6B)
private val MenuColor = Color(0xFF161616)

private val Scheme = darkColorScheme(
    primary = Yellow,
    onPrimary = Color.Black,
    secondaryContainer = Yellow.copy(alpha = 0.18f),
    onSecondaryContainer = Yellow,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    onSurfaceVariant = Muted,
    surfaceContainerLow = Color(0xFF0C0C0C),
    surfaceContainerHigh = Color(0xFF141414),
    outline = Color.White.copy(alpha = 0.15f),
    inverseSurface = Color(0xFF1C1C1C),
    inverseOnSurface = Color.White,
    inversePrimary = Yellow,
)

private val Pill = RoundedCornerShape(50)
private val CardShape = RoundedCornerShape(22.dp)
private val NoteShape = RoundedCornerShape(16.dp)

/** Faux glass for list items: translucent fill + light-catching edge. Cheap enough for long lists. */
fun Modifier.glass(shape: Shape) = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.09f), Color.White.copy(alpha = 0.03f))))
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.04f))), shape)

/** Solid amber for the one primary action on screen: slight top-to-bottom depth and a glossy top edge. */
fun Modifier.accent(shape: Shape) = this
    .background(Brush.verticalGradient(listOf(Color(0xFFFFD029), Color(0xFFFFB300))), shape)
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent)), shape)

/** Real frosted glass (blurs what scrolls behind). Blur needs Android 12+; older phones get the tint only. */
@Composable
fun Modifier.frosted(haze: HazeState, shape: Shape) = this
    .clip(shape)
    .hazeChild(haze, HazeStyle(Color.Black, HazeTint(Color.Black.copy(alpha = 0.45f)), blurRadius = 28.dp, noiseFactor = 0.05f))
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.25f), Color.White.copy(alpha = 0.05f))), shape)

/** Click with an iOS-style press: the button dips and dims under the finger instead of rippling. */
@Composable
fun Modifier.tap(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val k by animateFloatAsState(if (pressed) 0.9f else 1f, label = "press")
    return graphicsLayer { scaleX = k; scaleY = k; alpha = 1f - (1f - k) * 3.5f }
        .clickable(source, indication = null, enabled = enabled, onClick = onClick)
}

/** Soft amber glows so the glass has something to refract. */
@Composable
fun Glow(modifier: Modifier) = Canvas(modifier) {
    fun blob(x: Float, y: Float, r: Float, a: Float) = drawCircle(
        Brush.radialGradient(listOf(Yellow.copy(alpha = a), Color.Transparent), Offset(x, y), r), r, Offset(x, y),
    )
    blob(size.width * 0.1f, size.height * 0.08f, size.width * 0.9f, 0.30f)
    blob(size.width * 1.0f, size.height * 0.55f, size.width * 0.8f, 0.16f)
    blob(size.width * 0.2f, size.height * 1.0f, size.width * 0.9f, 0.20f)
}

// ---- Buttons (every one has a 44dp hit target) ----

/** Round icon button. Glass by default; [accent] = solid amber (primary action); [flat] = bare, muted icon for quiet bars. */
@Composable
fun CircleButton(
    icon: ImageVector, description: String, accent: Boolean = false, flat: Boolean = false, active: Boolean = false,
    onClick: () -> Unit,
) = Box(
    Modifier.size(44.dp).tap(onClick = onClick).then(
        when {
            accent -> Modifier.accent(CircleShape)
            flat -> if (active) Modifier.padding(4.dp).background(Yellow.copy(alpha = 0.16f), CircleShape) else Modifier
            else -> Modifier.glass(CircleShape)
        }
    ),
    contentAlignment = Alignment.Center,
) {
    val tint = when { accent -> Color.Black; active -> Yellow; flat -> Color(0xFFA6A6A6); else -> Color.White }
    Icon(icon, description, tint = tint, modifier = Modifier.size(if (flat) 22.dp else 20.dp))
}

/** Text button. [primary] = solid amber; otherwise glass. Disabled is a quiet glass outline, never a grey blob. */
@Composable
fun PillButton(label: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val on = primary && enabled
    Box(
        Modifier.height(44.dp).tap(enabled, onClick).then(if (on) Modifier.accent(Pill) else Modifier.glass(Pill))
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
            color = when { on -> Color.Black; enabled -> Color.White; else -> Color.White.copy(alpha = 0.32f) },
        )
    }
}

/** Small quiet pill for tabs and tags: amber-tinted when selected. [dot] = "has something in it". */
@Composable
fun Chip(label: String, selected: Boolean, icon: ImageVector? = null, dot: Boolean = false, onClick: () -> Unit) {
    val fg = if (selected) Yellow else Color(0xFFCFCFCF)
    Box(Modifier.height(44.dp).tap(onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.height(34.dp)
                .background(if (selected) Yellow.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f), Pill)
                .border(1.dp, if (selected) Yellow.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f), Pill)
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, null, tint = fg, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(label, color = fg, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            if (dot) {
                Spacer(Modifier.width(6.dp))
                Box(Modifier.size(6.dp).background(Yellow, CircleShape))
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    /** A prompt someone shared with us via a promptstore:// link, waiting to be shown. */
    private var incoming by mutableStateOf<Prompt?>(null)
    /** Text another app shared into Prompt Store; opens as a new prompt in the editor. */
    private var draft by mutableStateOf<Prompt?>(null)

    private fun handle(intent: android.content.Intent?) {
        if (intent?.action == android.content.Intent.ACTION_SEND) {
            val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)?.trim().orEmpty()
            // a promptstore:// link shared straight to us is still a link
            ShareLink.parse(text)?.let { incoming = it; return }
            if (text.isNotEmpty()) draft = Prompt(0, intent.getStringExtra(android.content.Intent.EXTRA_SUBJECT).orEmpty(), text)
        } else {
            ShareLink.parse(intent?.dataString)?.let { incoming = it }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        setContent {
            MaterialTheme(colorScheme = Scheme) {
                CompositionLocalProvider(LocalContentColor provides Color.White) { App(incoming, { incoming = null }, draft) { draft = null } }
            }
        }
    }
}

// ---- Screens ----

private enum class Tab { Projects, Notes, Main }

@Composable
fun App(incoming: Prompt? = null, onIncomingDone: () -> Unit = {}, draft: Prompt? = null, onDraftDone: () -> Unit = {}) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haze = remember { HazeState() }
    val db = remember { Db(ctx.applicationContext) }
    val prompts = remember { db.prompts().toMutableStateList() }
    val savedProjects = remember { db.projects().toMutableStateList() }
    var creatingProject by remember { mutableStateOf(false) }
    var deletingProject by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<Prompt?>(null) } // prompt waiting on the "include context?" question
    var tab by remember { mutableStateOf(Tab.Main) }
    var openProject by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    // null = editor closed; id 0 = new prompt
    var editing by remember { mutableStateOf<Prompt?>(null) }
    var headerPx by remember { mutableIntStateOf(0) }
    val headerDp = with(LocalDensity.current) { headerPx.toDp() }

    fun delete(p: Prompt) {
        val i = prompts.indexOf(p)
        prompts.removeAt(i)
        db.delete(p.id)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            // an import may have brought it back meanwhile; a second copy would crash the keyed list
            if (snackbar.showSnackbar("Prompt deleted", "Undo") == SnackbarResult.ActionPerformed && prompts.none { it.id == p.id }) {
                prompts.add(i.coerceAtMost(prompts.size), p)
                db.save(p)
            }
        }
    }

    fun copy(text: String) {
        clipboard.setText(AnnotatedString(text))
        // Android 13+ shows its own clipboard toast
        if (Build.VERSION.SDK_INT < 33) scope.launch { snackbar.showSnackbar("Copied") }
    }

    fun open(p: Prompt) { focus.clearFocus(); editing = p }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { exportZip(ctx, prompts.toList(), db.projects(), uri) }.isSuccess }
            snackbar.showSnackbar(if (ok) "Exported ${prompts.size} prompts" else "Export failed")
        }
    }
    // Import merges: prompts already here (same id) are kept as they are, so re-importing a backup adds no duplicates.
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val have = prompts.map { it.id }.toSet()
            val known = savedProjects.toList()
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    val (all, projectNames) = importZip(ctx, uri)
                    val incoming = all.distinctBy { it.id } // a hand-merged backup can repeat a prompt
                    val fresh = incoming.filter { it.id !in have }
                    val newProjects = (projectNames + fresh.flatMap { it.projects })
                        .filter { t -> t.isNotBlank() && known.none { it.equals(t, true) } }.distinctBy { it.lowercase() }
                    db.saveAll(fresh, newProjects)
                    Triple(incoming, fresh, newProjects)
                }
            }.getOrNull() ?: return@launch run { snackbar.showSnackbar("Not a Prompt Store export") }
            val (incoming, fresh, newProjects) = read
            savedProjects.addAll(newProjects)
            prompts.addAll(fresh.filter { f -> prompts.none { it.id == f.id } }); prompts.sortByDescending { it.id } // newest first, like the db
            snackbar.showSnackbar("Imported ${fresh.size} prompts" + if (fresh.size < incoming.size) " (${incoming.size - fresh.size} already here)" else "")
        }
    }
    var backupMenu by remember { mutableStateOf(false) }

    val projects = (savedProjects + prompts.flatMap { it.projects }).filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    val listPadding = PaddingValues(start = 12.dp, end = 12.dp, top = headerDp + 10.dp, bottom = 140.dp)

    BackHandler(enabled = openProject != null) { openProject = null }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Everything inside haze() is what the glass bars blur.
        Box(Modifier.fillMaxSize().haze(haze)) {
            Glow(Modifier.fillMaxSize())
            @Composable
            fun grid(shown: List<Prompt>, empty: String, cards: Boolean = false) =
                PromptList(shown, query, empty, listPadding, cards, ::open, { copy(it.body) }, ::delete, { if (it.context.isBlank() && shareImages(it, false).isEmpty()) shareSystem(ctx, it, false) else sharing = it }, { copy(ShareLink.build(it, withContext = true)) }) { p, thumb ->
                    val row = p.copy(thumb = thumb)
                    db.save(row)
                    prompts[prompts.indexOfFirst { it.id == p.id }] = row
                }
            when {
                tab == Tab.Notes -> grid(prompts, "No notes yet.\nTap + up top to add your first one.")
                tab == Tab.Main -> grid(prompts, "No prompts yet.\nTap + up top to add your first one.", cards = true)
                openProject != null ->
                    grid(prompts.filter { openProject in it.projects }, "This project is empty.\nTap + up top to add a prompt.")
                else -> ProjectList(projects, prompts, listPadding) { openProject = it; query = "" }
            }
        }

        // Floating glass header
        Column(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { headerPx = it.height } // whole bar, status bar inset included
                .frosted(haze, RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
        ) {
            run {
                val inProject = tab == Tab.Projects && openProject != null
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                    if (inProject) {
                        CircleButton(Ic.Back, "Back") { openProject = null }
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(
                        when (tab) { Tab.Main -> "Prompts"; Tab.Notes -> "Notes"; Tab.Projects -> openProject ?: "Projects" },
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (inProject) CircleButton(Ic.Trash, "Delete project", flat = true) { deletingProject = openProject }
                    Box {
                        CircleButton(Ic.Download, "Backup", flat = true) { backupMenu = true }
                        DropdownMenu(backupMenu, { backupMenu = false }, containerColor = MenuColor, shape = NoteShape) {
                            DropdownMenuItem(text = { Text("Export all as zip") }, leadingIcon = { Icon(Ic.Download, null, Modifier.size(18.dp)) },
                                onClick = { backupMenu = false; export.launch("prompt-store-${java.time.LocalDate.now()}.zip") })
                            DropdownMenuItem(text = { Text("Import zip") }, leadingIcon = { Icon(Ic.Upload, null, Modifier.size(18.dp)) },
                                onClick = { backupMenu = false; import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) })
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    if (tab == Tab.Projects && !inProject) {
                        CircleButton(Ic.Plus, "New project", accent = true) { creatingProject = true }
                    } else {
                        // inside a project the new prompt starts tagged with it
                        CircleButton(Ic.Plus, "New prompt", accent = true) {
                            editing = Prompt(0, "", "", listOfNotNull(openProject.takeIf { inProject }))
                        }
                    }
                }
                if (tab != Tab.Projects || inProject) {
                    Spacer(Modifier.height(10.dp))
                    SearchField(query, { query = it }, "Search", Modifier.fillMaxWidth())
                }
            }
        }

        // Floating glass nav: Projects · Main · Notes, three equal tabs
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 16.dp)
                .fillMaxWidth()
                .height(68.dp)
                .frosted(haze, Pill)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            fun go(t: Tab) {
                focus.clearFocus()
                if (t == Tab.Projects && tab == Tab.Projects) openProject = null
                if (t != tab) { tab = t; query = "" }
            }
            NavItem("Projects", Ic.Folder, tab == Tab.Projects, Modifier.weight(1f)) { go(Tab.Projects) }
            NavItem("Main", Ic.Home, tab == Tab.Main, Modifier.weight(1f)) { go(Tab.Main) }
            NavItem("Notes", Ic.Note, tab == Tab.Notes, Modifier.weight(1f)) { go(Tab.Notes) }
        }

        editing?.let { p ->
            PromptEditor(p, projects, ::copy, onClose = { editing = null }) { saved ->
                val i = prompts.indexOfFirst { it.id == saved.id }
                val row = if (i >= 0) saved else saved.copy(id = System.currentTimeMillis())
                db.save(row)
                if (i >= 0) prompts[i] = row else prompts.add(0, row)
                saved.projects.filter { t -> savedProjects.none { it.equals(t, true) } }.forEach { savedProjects.add(it) }
                editing = null
            }
        }

        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 92.dp),
        ) { Snackbar(it, shape = CardShape, containerColor = Color(0xFF1C1C1C), contentColor = Color.White, actionColor = Yellow) }
    }

    LaunchedEffect(draft) { if (draft != null) { editing = draft; onDraftDone() } }

    sharing?.let { p -> ShareDialog(p, onDismiss = { sharing = null }) { withCtx, keep -> sharing = null; shareSystem(ctx, p, withCtx, keep) } }

    incoming?.let { p ->
        IncomingDialog(
            p,
            onCopy = { copy(p.body) },
            onSave = {
                val row = p.copy(id = System.currentTimeMillis())
                db.save(row)
                prompts.add(0, row)
                onIncomingDone()
                scope.launch { snackbar.showSnackbar("Saved to your prompts") }
            },
            onDismiss = onIncomingDone,
        )
    }

    deletingProject?.let { name ->
        val count = prompts.count { p -> p.projects.any { it.equals(name, true) } }
        AlertDialog(
            onDismissRequest = { deletingProject = null },
            containerColor = Color(0xFF141414),
            shape = RoundedCornerShape(28.dp),
            title = { Text("Delete \"$name\"?", fontWeight = FontWeight.Bold) },
            text = { Text(if (count == 0) "The project is empty." else "Its $count prompt${if (count == 1) "" else "s"} stay in Main and Notes; only the project tag is removed.") },
            confirmButton = {
                PillButton("Delete", primary = true) {
                    db.deleteProject(name)
                    savedProjects.removeAll { it.equals(name, true) }
                    prompts.indices.forEach { i ->
                        val p = prompts[i]
                        if (p.projects.any { it.equals(name, true) }) prompts[i] = p.copy(projects = p.projects.filterNot { it.equals(name, true) })
                    }
                    deletingProject = null
                    openProject = null
                    scope.launch { snackbar.showSnackbar("Project deleted") }
                }
            },
            dismissButton = { PillButton("Cancel") { deletingProject = null } },
        )
    }

    if (creatingProject) {
        NewProjectDialog(onDismiss = { creatingProject = false }) { name ->
            val existing = projects.firstOrNull { it.equals(name, ignoreCase = true) }
            if (existing == null) {
                savedProjects.add(name)
                db.addProject(name)
            }
            creatingProject = false
            openProject = existing ?: name
        }
    }
}

/** Write the prompt to a .md file (plus its images, as sibling files) and hand them to Android's own share sheet. */
fun shareSystem(ctx: Context, p: Prompt, withContext: Boolean, keep: Set<String>? = null) {
    val dir = java.io.File(ctx.cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } } // keep only the latest
    val md = dir.resolve(shareFileName(p.title)).apply { writeText(shareMarkdown(p, withContext, keep)) }
    val images = shareImages(p, withContext).filter { keep == null || it in keep }
        .map { java.io.File(it) }.filter { it.exists() }
        .map { it.copyTo(dir.resolve(it.name), overwrite = true) }
    val uris = (listOf(md) + images).map { androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", it) }
    val send = if (uris.size == 1) {
        android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/markdown")
            .putExtra(android.content.Intent.EXTRA_STREAM, uris[0])
    } else {
        android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.putExtra(android.content.Intent.EXTRA_SUBJECT, p.title).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // the chooser needs the read grant too, or the share-sheet preview can't see the files
    send.clipData = android.content.ClipData.newRawUri(p.title, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
    ctx.startActivity(android.content.Intent.createChooser(send, null))
}

/**
 * Reads a zip made by Export and returns its prompts and projects; throws if it isn't one. Images are unpacked to a
 * scratch folder first and only the ones the prompts use move into the app, so a wrong zip leaves nothing behind and
 * a half-written file never lands in the images folder.
 */
fun importZip(ctx: Context, uri: Uri): Pair<List<Prompt>, List<String>> {
    val dir = java.io.File(ctx.filesDir, "images").apply { mkdirs() }
    val stage = java.io.File(ctx.cacheDir, "import").apply { deleteRecursively(); mkdirs() }
    try {
        var json: String? = null
        val input = ctx.contentResolver.openInputStream(uri) ?: error("can't read $uri")
        java.util.zip.ZipInputStream(input).use { zip ->
            generateSequence { zip.nextEntry }.filter { !it.isDirectory }.forEach { e ->
                val name = e.name.substringAfterLast('/')
                when {
                    name == "data.json" -> json = zip.readBytes().decodeToString()
                    importableImage.matches(name) -> stage.resolve(name).outputStream().use { zip.copyTo(it) }
                }
            }
        }
        val data = parseExport(json ?: error("no data.json"), dir.absolutePath)
        data.first.flatMap { shareImages(it, withContext = true) }.distinct().forEach { path ->
            val target = java.io.File(path)
            val staged = stage.resolve(target.name)
            if (!target.exists() && staged.exists()) staged.renameTo(target) // same filesystem: atomic
        }
        return data
    } finally {
        stage.deleteRecursively()
    }
}

/** Everything into one zip at [uri] (picked by the user): data.json, a .md per prompt, and every image they use. */
fun exportZip(ctx: Context, prompts: List<Prompt>, projects: List<String>, uri: Uri) {
    val out = ctx.contentResolver.openOutputStream(uri) ?: error("can't write $uri")
    java.util.zip.ZipOutputStream(out).use { zip ->
        exportFiles(prompts, projects).forEach { (name, text) ->
            zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
        }
        // image files have unique (UUID) names, so they all sit flat next to the .md files that link them
        prompts.flatMap { shareImages(it, withContext = true) }.distinct().map { java.io.File(it) }.filter { it.exists() }.forEach { f ->
            zip.putNextEntry(java.util.zip.ZipEntry("$EXPORT_DIR/${f.name}")); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
        }
    }
}

/** Asked before sharing: include the context? which images? Some agents only take a few, so the user picks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShareDialog(p: Prompt, onDismiss: () -> Unit, onShare: (withContext: Boolean, keep: Set<String>) -> Unit) {
    var withCtx by remember { mutableStateOf(p.context.isNotBlank()) }
    val images = shareImages(p, withCtx)
    val off = remember { mutableStateListOf<String>() } // unticked; everything starts ticked
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141414),
        shape = RoundedCornerShape(28.dp),
        title = { Text("Share", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (p.context.isNotBlank()) {
                    Chip("Include context", withCtx, if (withCtx) Ic.Check else null) { withCtx = !withCtx }
                    Text(p.context, color = Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (images.isNotEmpty()) {
                    Text("Images · tap to leave out", color = Yellow, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        images.forEach { path ->
                            val on = path !in off
                            val shape = RoundedCornerShape(12.dp)
                            Box(Modifier.size(72.dp).tap { if (on) off.add(path) else off.remove(path) }
                                .border(2.dp, if (on) Yellow else Color.Transparent, shape).clip(shape)) {
                                Thumb(path, Modifier.fillMaxSize().graphicsLayer { alpha = if (on) 1f else 0.3f }, maxPx = 256)
                                if (on) Icon(Ic.Check, null, tint = Color.Black,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp).background(Yellow, CircleShape).padding(2.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { PillButton("Share", primary = true) { onShare(withCtx, images.filter { it !in off }.toSet()) } },
        dismissButton = { PillButton("Cancel", onClick = onDismiss) },
    )
}

/** Shown when the app is opened from a shared link. */
@Composable
fun IncomingDialog(p: Prompt, onCopy: () -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141414),
        shape = RoundedCornerShape(28.dp),
        title = { Text(p.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Shared prompt", color = Yellow, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text(p.body)
                if (p.context.isNotBlank()) {
                    Text("CONTEXT", color = Yellow, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text(p.context, color = Muted)
                }
            }
        },
        confirmButton = { PillButton("Copy prompt", primary = true) { onCopy() } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Close", onClick = onDismiss)
                PillButton("Save", onClick = onSave)
            }
        },
    )
}

@Composable
fun NewProjectDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141414),
        shape = RoundedCornerShape(28.dp),
        title = { Text("New project", fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                name, { name = it },
                placeholder = { Text("Project name") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                // the keyboard can cover the buttons, so its Done key creates too
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onCreate(name.trim()) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Yellow,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.15f),
                    cursorColor = Yellow,
                ),
            )
        },
        confirmButton = { PillButton("Create", primary = true, enabled = name.isNotBlank()) { onCreate(name.trim()) } },
        dismissButton = { PillButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
fun NavItem(label: String, icon: ImageVector, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (selected) Yellow else Color(0xFF9A9A9A)
    Column(
        modifier.height(56.dp).tap(onClick = onClick)
            .background(if (selected) Yellow.copy(alpha = 0.13f) else Color.Transparent, Pill),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, color = color, style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
fun SearchField(query: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(Ic.Search, null, Modifier.size(20.dp)) },
        trailingIcon = if (query.isEmpty()) null else ({ CircleButton(Ic.Close, "Clear", flat = true) { onChange("") } }),
        singleLine = true,
        shape = Pill,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.White.copy(alpha = 0.10f),
            unfocusedContainerColor = Color.White.copy(alpha = 0.07f),
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedLeadingIconColor = Yellow,
            cursorColor = Yellow,
        ),
        modifier = modifier.heightIn(min = 52.dp),
    )
}

@Composable
fun ProjectList(projects: List<String>, prompts: List<Prompt>, padding: PaddingValues, onOpen: (String) -> Unit) {
    if (projects.isEmpty()) {
        Empty("No projects yet.\nTap + up top to create one.")
        return
    }
    LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(projects, key = { it }) { name ->
            val count = prompts.count { name in it.projects }
            Row(
                Modifier.fillMaxWidth().glass(CardShape).clickable { onOpen(name) }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Ic.Folder, null, tint = Yellow, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(14.dp))
                Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    "$count",
                    color = Yellow,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.background(Yellow.copy(alpha = 0.14f), Pill).padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** Notes as a plain list, same look as the Projects list. */
@Composable
fun PromptList(
    prompts: List<Prompt>,
    query: String,
    emptyText: String,
    padding: PaddingValues,
    cards: Boolean, // Main shows Keep-style cards; Notes and projects show plain rows
    onClick: (Prompt) -> Unit,
    onCopy: (Prompt) -> Unit,
    onDelete: (Prompt) -> Unit,
    onShare: (Prompt) -> Unit,
    onCopyLink: (Prompt) -> Unit,
    onThumb: (Prompt, String) -> Unit, // "" removes the thumbnail
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf<Prompt?>(null) } // note whose thumbnail is being picked
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val p = target ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch { withContext(Dispatchers.IO) { importImage(ctx, uri, 512) }?.let { onThumb(p, it) } }
    }
    val shown = prompts.filter { "${it.title} ${it.body} ${it.projects.joinToString(" ")} ${it.context}".contains(query, ignoreCase = true) }
    if (shown.isEmpty()) {
        Empty(if (prompts.isEmpty()) emptyText else "No matches.")
        return
    }
    val pickFor = { p: Prompt -> target = p; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    if (cards) {
        val state = rememberLazyStaggeredGridState()
        // a new note lands first; without this the grid stays anchored on the old first card and hides it above
        LaunchedEffect(shown.first().id) { state.scrollToItem(0) }
        LazyVerticalStaggeredGrid(
            StaggeredGridCells.Fixed(2), state = state, contentPadding = padding,
            verticalItemSpacing = 10.dp, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(shown, key = { it.id }) { p ->
                NoteCard(p, Modifier.animateItem(), { onClick(p) }, { onCopy(p) }, { onDelete(p) }, { pickFor(p) }, { onThumb(p, "") }, { onShare(p) }, { onCopyLink(p) })
            }
        }
    } else {
        val state = rememberLazyListState()
        LaunchedEffect(shown.first().id) { state.scrollToItem(0) }
        LazyColumn(state = state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shown, key = { it.id }) { p ->
                NoteRow(p, Modifier.animateItem(), { onClick(p) }, { onCopy(p) }, { onDelete(p) }, { pickFor(p) }, { onThumb(p, "") }, { onShare(p) }, { onCopyLink(p) })
            }
        }
    }
}

@Composable
fun Empty(text: String) {
    Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(text, color = Muted, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}

/** One note row: thumbnail (or note icon), title, one-line teaser. Tap opens; long-press: Copy / thumbnail / Delete. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoteRow(
    p: Prompt, modifier: Modifier, onClick: () -> Unit, onCopy: () -> Unit, onDelete: () -> Unit,
    onPickThumb: () -> Unit, onRemoveThumb: () -> Unit, onShare: () -> Unit, onCopyLink: () -> Unit,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    // a nameless prompt is titled by its first line; don't show that line twice
    val teaser = remember(p.title, p.body) { plainPreview(p.body).removePrefix(p.title).trim().replace('\n', ' ') }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().glass(CardShape).combinedClickable(
                onClick = onClick,
                onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true },
            ).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val thumbShape = RoundedCornerShape(12.dp)
            if (p.thumb.isNotEmpty()) {
                Thumb(p.thumb, Modifier.size(48.dp).clip(thumbShape))
            } else {
                Box(Modifier.size(48.dp).background(Yellow.copy(alpha = 0.10f), thumbShape), contentAlignment = Alignment.Center) {
                    Icon(Ic.Note, null, tint = Yellow, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(p.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = teaser.ifEmpty { p.context }
                if (sub.isNotEmpty() && p.thumb.isEmpty()) { // with a thumbnail, the title alone
                    Text(sub, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (p.projects.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                Text(
                    p.projects.first() + if (p.projects.size > 1) " +${p.projects.size - 1}" else "",
                    color = Yellow, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    modifier = Modifier.widthIn(max = 96.dp).background(Yellow.copy(alpha = 0.13f), Pill).padding(horizontal = 8.dp, vertical = 3.dp),
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        NoteMenu(menu, p.thumb.isNotEmpty(), { menu = false }, onCopy, onShare, onCopyLink, onPickThumb, onRemoveThumb, onDelete)
    }
}

/** Long-press menu shared by rows and cards. */
@Composable
fun NoteMenu(
    open: Boolean, hasThumb: Boolean, onDismiss: () -> Unit,
    onCopy: () -> Unit, onShare: () -> Unit, onCopyLink: () -> Unit, onPickThumb: () -> Unit, onRemoveThumb: () -> Unit, onDelete: () -> Unit,
) {
    DropdownMenu(open, onDismiss, containerColor = MenuColor, shape = NoteShape) {
        DropdownMenuItem(
            text = { Text("Copy") },
            leadingIcon = { Icon(Ic.Copy, null, Modifier.size(18.dp)) },
            onClick = { onDismiss(); onCopy() },
        )
        DropdownMenuItem(
            text = { Text("Share") },
            leadingIcon = { Icon(Ic.Share, null, Modifier.size(18.dp)) },
            onClick = { onDismiss(); onShare() },
        )
        DropdownMenuItem(
            text = { Text("Copy link") },
            leadingIcon = { Icon(Ic.Link, null, Modifier.size(18.dp)) },
            onClick = { onDismiss(); onCopyLink() },
        )
        DropdownMenuItem(
            text = { Text(if (hasThumb) "Change thumbnail" else "Add thumbnail") },
            leadingIcon = { Icon(Ic.Image, null, Modifier.size(18.dp)) },
            onClick = { onDismiss(); onPickThumb() },
        )
        if (hasThumb) {
            DropdownMenuItem(
                text = { Text("Remove thumbnail") },
                leadingIcon = { Icon(Ic.Close, null, Modifier.size(18.dp)) },
                onClick = { onDismiss(); onRemoveThumb() },
            )
        }
        DropdownMenuItem(
            text = { Text("Delete", color = Danger) },
            leadingIcon = { Icon(Ic.Trash, null, Modifier.size(18.dp), tint = Danger) },
            onClick = { onDismiss(); onDelete() },
        )
    }
}

/** Keep-style card: cover on top, bold title, a plain-text teaser, project pills. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun NoteCard(
    p: Prompt, modifier: Modifier, onClick: () -> Unit, onCopy: () -> Unit, onDelete: () -> Unit,
    onPickThumb: () -> Unit, onRemoveThumb: () -> Unit, onShare: () -> Unit, onCopyLink: () -> Unit,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val teaser = remember(p.title, p.body) { plainPreview(p.body).removePrefix(p.title).trim() }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().glass(NoteShape).combinedClickable(
                onClick = onClick,
                onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true },
            ),
        ) {
            if (p.thumb.isNotEmpty()) Thumb(p.thumb, Modifier.fillMaxWidth(), natural = true)
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (teaser.isNotEmpty() && p.thumb.isEmpty()) { // with a thumbnail, the title alone
                    Text(teaser, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFA8A8A8),
                        maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
                if (p.projects.isNotEmpty()) {
                    FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                        p.projects.forEach {
                            Text(it, color = Yellow, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.background(Yellow.copy(alpha = 0.13f), Pill).padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                    }
                }
            }
        }
        NoteMenu(menu, p.thumb.isNotEmpty(), { menu = false }, onCopy, onShare, onCopyLink, onPickThumb, onRemoveThumb, onDelete)
    }
}

private enum class Bubble { Prompt, Context, Project }

/**
 * Full-screen editor, quiet like Obsidian: a thin bar, cover + big Name, then three small pills (Prompt, Context,
 * Projects) that each open a panel. Prompt and Context are Markdown, styled live as you type; the eye switches to the
 * fully rendered reading view. Back saves.
 */
@Composable
fun PromptEditor(p: Prompt, projects: List<String>, onCopy: (String) -> Unit, onClose: () -> Unit, onSave: (Prompt) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(p.title) }
    var text by remember { mutableStateOf(TextFieldValue(p.body)) }
    var context by remember { mutableStateOf(TextFieldValue(p.context)) }
    var thumb by remember { mutableStateOf(p.thumb) }
    val tags = remember { p.projects.toMutableStateList() }
    var open by remember { mutableStateOf(Bubble.Prompt) }
    var reading by remember { mutableStateOf(false) }
    var thumbMenu by remember { mutableStateOf(false) }

    val pickThumb = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { withContext(Dispatchers.IO) { importImage(ctx, uri, 512) }?.let { thumb = it } }
    }
    // An attached image goes into the open panel (Prompt or Context) at the cursor.
    val pickInline = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            // copied into the app's private storage; the picked originals are never referenced again
            val paths = withContext(Dispatchers.IO) { uris.mapNotNull { importImage(ctx, it, 1600) } }
            if (paths.isEmpty()) return@launch
            val md = paths.joinToString("") { "\n![](${Uri.fromFile(java.io.File(it))})\n" }
            if (open == Bubble.Context) context = context.insert(md) else text = text.insert(md)
        }
    }
    val imagesOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    fun close() {
        val t = text.text.trim()
        if (t.isEmpty()) return onClose() // nothing to keep
        onSave(p.copy(title = name.trim().ifEmpty { plainPreview(t).lineSequence().first().ifEmpty { "Untitled" } }, body = t, context = context.text.trim(),
            projects = tags.toList(), thumb = thumb))
    }
    BackHandler { close() }

    Column(
        Modifier.fillMaxSize().background(Color.Black).clickable(enabled = false) {} // swallow taps meant for the list below
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            CircleButton(Ic.Back, "Back", flat = true, onClick = ::close)
            Spacer(Modifier.weight(1f))
            if (open != Bubble.Project) {
                CircleButton(Ic.Image, "Attach images", flat = true) { pickInline.launch(imagesOnly) }
                CircleButton(Ic.Eye, if (reading) "Back to editing" else "Reading view", flat = true, active = reading) { reading = !reading }
            }
            CircleButton(Ic.Copy, "Copy prompt", flat = true) { if (text.text.isNotBlank()) onCopy(text.text.trim()) }
            Spacer(Modifier.width(8.dp))
            PillButton("Save", primary = true, enabled = text.text.isNotBlank(), onClick = ::close)
        }

        Column(Modifier.padding(horizontal = 24.dp).weight(1f)) {
            // Cover thumbnail + Name
            Row(Modifier.padding(top = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    val shape = RoundedCornerShape(14.dp)
                    Box(
                        Modifier.size(56.dp).tap { if (thumb.isEmpty()) pickThumb.launch(imagesOnly) else thumbMenu = true }.glass(shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (thumb.isEmpty()) Icon(Ic.Note, "Add cover image", tint = Yellow.copy(alpha = 0.9f), modifier = Modifier.size(26.dp))
                        else Thumb(thumb, Modifier.fillMaxSize())
                    }
                    DropdownMenu(thumbMenu, { thumbMenu = false }, containerColor = MenuColor, shape = NoteShape) {
                        DropdownMenuItem(text = { Text("Change cover") }, onClick = { thumbMenu = false; pickThumb.launch(imagesOnly) })
                        DropdownMenuItem(text = { Text("Remove cover", color = Danger) }, onClick = { thumbMenu = false; thumb = "" })
                    }
                }
                Spacer(Modifier.width(14.dp))
                Field(name, { name = it }, "Untitled", MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    singleLine = true, modifier = Modifier.weight(1f))
            }

            // The three bubbles, kept small like a note's properties
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Prompt", open == Bubble.Prompt, Ic.Note) { open = Bubble.Prompt }
                Chip("Context", open == Bubble.Context, Ic.Text, dot = context.text.isNotBlank() && open != Bubble.Context) { open = Bubble.Context }
                Chip(if (tags.isEmpty()) "Projects" else "Projects · ${tags.size}", open == Bubble.Project, Ic.Folder) { open = Bubble.Project }
            }
            HorizontalDivider(Modifier.padding(top = 6.dp, bottom = 16.dp), color = Color.White.copy(alpha = 0.08f))

            Crossfade(open to reading, Modifier.weight(1f), label = "panel") { (b, read) ->
                when {
                    b == Bubble.Project -> ProjectTags(projects, tags)
                    read -> {
                        val md = if (b == Bubble.Context) context.text else text.text
                        if (md.isBlank()) Text("Nothing to read yet.", color = Muted)
                        else MarkdownView(md, Modifier.fillMaxSize())
                    }
                    b == Bubble.Prompt -> MdField(text, { text = it }, "Write your prompt… Markdown is styled as you type.")
                    else -> MdField(context, { context = it }, "What is it for? Which AI, when to use it, notes…")
                }
            }
        }
    }
}

private val LivePreview = VisualTransformation { TransformedText(styleMarkdown(it.text), OffsetMapping.Identity) }

/** Multi-line Markdown text area with live preview (the text itself is untouched, only styled). */
@Composable
fun MdField(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, placeholder: String) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = Color(0xFFE4E4E4), fontSize = 17.sp, lineHeight = 27.sp)
    BasicTextField(
        value, onChange,
        modifier = Modifier.fillMaxSize(),
        cursorBrush = SolidColor(Yellow),
        textStyle = style,
        visualTransformation = LivePreview,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { inner ->
            Box {
                if (value.text.isEmpty()) Text(placeholder, style = style, color = Color(0xFF555555))
                inner()
            }
        },
    )
}

/** Image from a local file path, decoded off the main thread. [natural] sizes the box to the image's own shape (within reason). */
@Composable
fun Thumb(path: String, modifier: Modifier, natural: Boolean = false, maxPx: Int = 0) {
    val bmp by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            // [maxPx] > 0: decode a power-of-two smaller copy, so a small tile doesn't hold a full-size bitmap
            var sample = 1
            if (maxPx > 0) {
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(path, it) }
                while (maxOf(b.outWidth, b.outHeight) / (sample * 2) >= maxPx) sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }
    }
    val ratio = bmp?.let { it.width.toFloat() / it.height }?.coerceIn(0.7f, 2f) ?: 1.5f
    Box((if (natural) modifier.aspectRatio(ratio) else modifier).background(Color.White.copy(alpha = 0.06f))) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** Projects as tags: tap to toggle, "New" to make one on the spot. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectTags(all: List<String>, tags: MutableList<String>) {
    var adding by remember { mutableStateOf(false) }
    var newTag by remember { mutableStateOf("") }
    fun addNew() {
        val t = newTag.trim()
        if (t.isNotEmpty()) {
            val name = (all + tags).firstOrNull { it.equals(t, ignoreCase = true) } ?: t
            if (name !in tags) tags.add(name)
        }
        newTag = ""; adding = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Tap to tag this prompt with one or more projects.", color = Muted, style = MaterialTheme.typography.bodyMedium)
        // chips are 44dp tall hit boxes around a 34dp pill, so rows need no extra spacing
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
            (all + tags).distinct().forEach { name ->
                val on = name in tags
                Chip(name, on, if (on) Ic.Check else null) { if (on) tags.remove(name) else tags.add(name) }
            }
            if (adding) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
                    Field(newTag, { newTag = it }, "Project name", MaterialTheme.typography.labelLarge, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addNew() }),
                        modifier = Modifier.border(1.dp, Yellow, Pill).padding(horizontal = 14.dp, vertical = 8.dp)
                            .widthIn(min = 120.dp).focusRequester(focus))
                }
            } else {
                Chip("New", false, Ic.Plus) { adding = true }
            }
        }
    }
}

/** Borderless text field with a placeholder and yellow cursor. */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) = BasicTextField(
    value, onChange,
    modifier = modifier,
    singleLine = singleLine,
    cursorBrush = SolidColor(Yellow),
    textStyle = style.copy(color = Color.White),
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
    decorationBox = { inner ->
        Box {
            if (value.isEmpty()) Text(placeholder, style = style, color = Color(0xFF555555))
            inner()
        }
    },
)
