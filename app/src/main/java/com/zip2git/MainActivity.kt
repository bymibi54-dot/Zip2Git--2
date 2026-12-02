package com.zip2git

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream

// GitHub dark palette
private val Bg = Color(0xFF0D1117)
private val Card = Color(0xFF161B22)
private val Border = Color(0xFF30363D)
private val TextMain = Color(0xFFE6EDF3)
private val Muted = Color(0xFF8B949E)
private val Green = Color(0xFF238636)
private val Blue = Color(0xFF58A6FF)
private val Red = Color(0xFFF85149)
private val LogBg = Color(0xFF010409)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheme = darkColorScheme(
            primary = Green, onPrimary = Color.White,
            background = Bg, onBackground = TextMain,
            surface = Card, onSurface = TextMain,
            secondaryContainer = Color(0xFF1F3A5F), onSecondaryContainer = Blue,
            outline = Border, onSurfaceVariant = Muted
        )
        setContent { MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize(), color = Bg) { Screen() } } }
    }
}

private fun displayName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (c.moveToFirst() && i >= 0) c.getString(i) else null
    } ?: "project.zip"

private fun repoNameFrom(file: String) =
    file.removeSuffix(".zip").replace(Regex("[^A-Za-z0-9._-]"), "-").trim('-')

private fun readZip(ctx: Context, uri: Uri): List<Pair<String, ByteArray>> {
    val out = mutableListOf<Pair<String, ByteArray>>()
    ctx.contentResolver.openInputStream(uri)!!.use { ins ->
        ZipInputStream(ins).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val n = e.name.replace('\\', '/').trimStart('/')
                val bad = e.isDirectory || n.startsWith("__MACOSX/") || n.endsWith(".DS_Store") ||
                    n.startsWith(".git/") || n.split('/').contains("..")
                if (!bad) out.add(n to z.readBytes())
                e = z.nextEntry
            }
        }
    }
    if (out.isNotEmpty() && out.all { it.first.contains('/') } &&
        out.map { it.first.substringBefore('/') }.toSet().size == 1) {
        return out.map { it.first.substringAfter('/') to it.second }
    }
    return out
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = Card, shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Border), modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, color = TextMain, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            content()
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Blue, unfocusedBorderColor = Border,
    focusedLabelColor = Blue, unfocusedLabelColor = Muted,
    cursorColor = Blue, focusedTextColor = TextMain, unfocusedTextColor = TextMain
)

@Composable
fun Screen() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("zip2git", Context.MODE_PRIVATE) }
    var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
    var user by remember { mutableStateOf("") }
    var updateMode by remember { mutableStateOf(false) }
    var repoName by remember { mutableStateOf("") }
    var private by remember { mutableStateOf(true) }
    var repos by remember { mutableStateOf<List<Repo>>(emptyList()) }
    var selected by remember { mutableStateOf<Repo?>(null) }
    var query by remember { mutableStateOf("") }
    var branch by remember { mutableStateOf("") }
    var replaceAll by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Update from Zip2Git") }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf(0) }
    var resultUrl by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            uri = u
            fileName = displayName(ctx, u)
            if (repoName.isBlank()) repoName = repoNameFrom(fileName)
        }
    }

    fun addLog(s: String) { log = (log + "\n" + s).trim() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .statusBarsPadding().navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Zip2Git", color = TextMain, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Unzip a project and push it to GitHub", color = Muted, fontSize = 13.sp)

        // 1 — Account
        SectionCard("1 · Account") {
            OutlinedTextField(
                value = token, onValueChange = { token = it }, label = { Text("GitHub token (PAT)") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true,
                colors = fieldColors(), modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = token.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            user = withContext(Dispatchers.IO) { GitHubApi(token.trim()).login() }
                            prefs.edit().putString("token", token.trim()).apply()
                            addLog("Connected as $user")
                        } catch (e: Exception) { user = ""; addLog("Login failed: ${e.message}") }
                        busy = false
                    }
                }
            ) { Text(if (user.isEmpty()) "Connect GitHub" else "✓ Connected as $user") }
        }

        // 2 — ZIP
        SectionCard("2 · Project file") {
            OutlinedButton(
                onClick = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                border = BorderStroke(1.dp, Border), modifier = Modifier.fillMaxWidth()
            ) { Text(if (fileName.isEmpty()) "Choose ZIP file" else "📦 $fileName", color = if (fileName.isEmpty()) Blue else TextMain) }
        }

        // 3 — Destination
        SectionCard("3 · Destination") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !updateMode, onClick = { updateMode = false }, label = { Text("New repo") })
                FilterChip(selected = updateMode, onClick = { updateMode = true }, label = { Text("Existing repo") })
            }
            if (!updateMode) {
                OutlinedTextField(
                    value = repoName, onValueChange = { repoName = it }, label = { Text("Repository name") },
                    singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = private, onCheckedChange = { private = it })
                    Spacer(Modifier.width(10.dp))
                    Text(if (private) "🔒 Private" else "🌍 Public", color = TextMain)
                }
            } else {
                OutlinedButton(
                    enabled = token.isNotBlank() && !busy, border = BorderStroke(1.dp, Border),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                repos = withContext(Dispatchers.IO) { GitHubApi(token.trim()).listRepos() }
                                addLog("Loaded ${repos.size} repos")
                            } catch (e: Exception) { addLog("Error: ${e.message}") }
                            busy = false
                        }
                    }
                ) { Text(if (repos.isEmpty()) "Load my repositories" else "Reload repositories", color = Blue) }

                if (repos.isNotEmpty()) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, label = { Text("Search") },
                        singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth()
                    )
                    Column(Modifier.fillMaxWidth().background(LogBg, RoundedCornerShape(8.dp))) {
                        repos.filter { it.fullName.contains(query, ignoreCase = true) }.take(12).forEach { r ->
                            val sel = selected == r
                            Row(
                                Modifier.fillMaxWidth()
                                    .background(if (sel) Color(0xFF1F3A5F) else Color.Transparent)
                                    .clickable { selected = r; branch = r.branch }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(r.fullName, color = if (sel) Blue else TextMain, modifier = Modifier.weight(1f))
                                if (r.private) Text("🔒", fontSize = 12.sp)
                                if (sel) Text("  ✓", color = Blue)
                            }
                        }
                    }
                }
                if (selected != null) {
                    OutlinedTextField(
                        value = branch, onValueChange = { branch = it }, label = { Text("Branch") },
                        singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = message, onValueChange = { message = it }, label = { Text("Commit message") },
                        colors = fieldColors(), modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = replaceAll, onCheckedChange = { replaceAll = it })
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (replaceAll) "Mirror ZIP exactly (deletes other files)" else "Add / overwrite only",
                            color = if (replaceAll) Red else TextMain, fontSize = 14.sp
                        )
                    }
                }
            }
        }

        // 4 — Push
        val ready = !busy && uri != null && token.isNotBlank() &&
            (if (updateMode) selected != null && branch.isNotBlank() else repoName.isNotBlank())
        SectionCard("4 · Push") {
            Button(
                enabled = ready, modifier = Modifier.fillMaxWidth().height(50.dp),
                onClick = {
                    scope.launch {
                        busy = true; log = ""; resultUrl = ""; done = 0; total = 0
                        try {
                            val api = GitHubApi(token.trim())
                            val files = withContext(Dispatchers.IO) { readZip(ctx, uri!!) }
                            if (files.isEmpty()) error("ZIP is empty")
                            total = files.size
                            addLog("Unzipped ${files.size} files")
                            val repo: Repo
                            val br: String
                            val msg: String
                            if (updateMode) {
                                repo = selected!!; br = branch.trim(); msg = message.ifBlank { "Update from Zip2Git" }
                            } else {
                                repo = withContext(Dispatchers.IO) { api.createRepo(repoName.trim(), private) }
                                br = repo.branch; msg = "Initial commit from Zip2Git"
                                addLog("Created ${repo.fullName}")
                            }
                            withContext(Dispatchers.IO) {
                                api.push(repo, br, files, msg, updateMode && replaceAll) { i, _ -> done = i }
                            }
                            addLog("Pushed to ${repo.fullName}@$br")
                            resultUrl = "https://github.com/${repo.fullName}/tree/$br"
                        } catch (e: Exception) { addLog("Error: ${e.message}") }
                        busy = false
                    }
                }
            ) { Text(if (updateMode) "Unzip & Push update" else "Unzip & Push", fontSize = 16.sp) }

            if (busy && total > 0) {
                LinearProgressIndicator(
                    progress = { done.toFloat() / total }, color = Green, trackColor = Border,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("$done / $total files  (${done * 100 / total}%)", color = Muted, fontSize = 12.sp)
            } else if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Green, trackColor = Border)
            }

            if (log.isNotEmpty()) {
                Text(
                    log, color = if (log.contains("Error") || log.contains("failed")) Red else Muted,
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().background(LogBg, RoundedCornerShape(8.dp)).padding(12.dp)
                )
            }
        }

        // Success
        if (resultUrl.isNotEmpty()) {
            Surface(
                color = Color(0xFF0F2A1A), shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Green), modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("✓ Pushed successfully", color = Color(0xFF3FB950), fontWeight = FontWeight.SemiBold)
                    Text(resultUrl, color = Blue, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(resultUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text("Open on GitHub") }
                        OutlinedButton(
                            border = BorderStroke(1.dp, Border),
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("url", resultUrl))
                                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
                            }
                        ) { Text("Copy link", color = TextMain) }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
