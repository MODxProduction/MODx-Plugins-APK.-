package app.modx.pelladev

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

private val Bg = Color(0xFF090E1B)
private val Panel = Color(0xFF131D30)
private val Panel2 = Color(0xFF1C2A42)
private val Purple = Color(0xFF7657F6)
private val Cyan = Color(0xFF57B7FF)
private val Green = Color(0xFF36D6A0)
private val MainText = Color(0xFFF3F6FF)
private val Muted = Color(0xFF9AAAC4)
private const val MCP_URL = "https://api.pella.app/mcp"

data class PellaAccount(val id: String, val label: String, val token: String)
data class PellaTool(val name: String, val description: String, val schema: JSONObject)

class AccountVault(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "pella_dev_vault",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun accounts(): List<PellaAccount> {
        val array = JSONArray(prefs.getString("accounts", "[]") ?: "[]")
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let {
                PellaAccount(it.optString("id"), it.optString("label"), it.optString("token"))
            }
        }.filter { it.id.isNotBlank() && it.token.isNotBlank() }
    }

    fun save(accounts: List<PellaAccount>) {
        val array = JSONArray()
        accounts.forEach {
            array.put(JSONObject().put("id", it.id).put("label", it.label).put("token", it.token))
        }
        prefs.edit().putString("accounts", array.toString()).apply()
    }

    fun acceptedTerms(): Boolean = prefs.getBoolean("terms_v1", false)
    fun acceptTerms() { prefs.edit().putBoolean("terms_v1", true).apply() }
}

class PellaMcpClient(private val token: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val media = "application/json; charset=utf-8".toMediaType()
    private var id = 0
    private var sessionId: String? = null
    private var initialized = false

    private fun post(payload: JSONObject, notification: Boolean = false): JSONObject {
        val builder = Request.Builder()
            .url(MCP_URL)
            .header("Authorization", "Bearer " + token)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", "2025-03-26")
            .post(payload.toString().toRequestBody(media))
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        http.newCall(builder.build()).execute().use { response ->
            if (response.code == 401) throw IllegalStateException("Authentication failed. Check your Pella API key.")
            if (response.code == 403) throw IllegalStateException("Pella denied this action. Check key permissions.")
            if (!response.isSuccessful && !(notification && response.code == 202)) {
                throw IllegalStateException("Pella returned HTTP " + response.code + ".")
            }
            response.header("Mcp-Session-Id")?.let { sessionId = it }
            val raw = response.body?.string().orEmpty()
            if (raw.isBlank()) return JSONObject()
            val trimmed = raw.trim()
            val parsed = if (trimmed.startsWith("{")) JSONObject(trimmed) else {
                val data = trimmed.lineSequence()
                    .filter { it.startsWith("data:") }
                    .map { it.removePrefix("data:").trim() }
                    .filter { it.isNotBlank() && it != "[DONE]" }
                    .lastOrNull() ?: throw IllegalStateException("Unsupported MCP response.")
                JSONObject(data)
            }
            parsed.optJSONObject("error")?.let {
                throw IllegalStateException(it.optString("message", "MCP request failed"))
            }
            return parsed.optJSONObject("result") ?: parsed
        }
    }

    @Synchronized
    fun discoverTools(): List<PellaTool> {
        if (!initialized) {
            id++
            post(JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("method", "initialize")
                .put("params", JSONObject()
                    .put("protocolVersion", "2025-03-26")
                    .put("capabilities", JSONObject())
                    .put("clientInfo", JSONObject().put("name", "Pella Dev Android").put("version", "1.0.0"))))
            post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), true)
            initialized = true
        }
        val result = call("tools/list", JSONObject())
        val array = result.optJSONArray("tools") ?: JSONArray()
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { item ->
                val name = item.optString("name")
                if (name.isBlank()) null else PellaTool(
                    name, item.optString("description"), item.optJSONObject("inputSchema") ?: JSONObject()
                )
            }
        }
    }

    @Synchronized
    fun invoke(name: String, args: JSONObject): String {
        val result = call("tools/call", JSONObject().put("name", name).put("arguments", args))
        if (result.optBoolean("isError")) throw IllegalStateException("Pella tool returned an error.")
        val content = result.optJSONArray("content") ?: return result.toString(2)
        return (0 until content.length()).mapNotNull { i ->
            content.optJSONObject(i)?.let { block ->
                if (block.optString("type") == "text") block.optString("text") else block.toString()
            }
        }.joinToString("\n").ifBlank { result.toString(2) }
    }

    private fun call(method: String, params: JSONObject): JSONObject {
        id++
        return post(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params))
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PellaDevApp(AccountVault(applicationContext)) }
    }
}

@Composable
fun PellaDevApp(vault: AccountVault) {
    var accounts by remember { mutableStateOf(vault.accounts()) }
    var activeId by remember { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }
    var accepted by remember { mutableStateOf(vault.acceptedTerms()) }
    var terms by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("Home") }
    var tools by remember { mutableStateOf<List<PellaTool>>(emptyList()) }
    var servers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var status by remember { mutableStateOf("Not connected") }
    var output by remember { mutableStateOf("Connect a Pella account to load your workspace.") }
    var busy by remember { mutableStateOf(false) }
    var addAccount by remember { mutableStateOf(false) }
    var switchAccount by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("Pella account") }
    var token by remember { mutableStateOf("") }
    var selectedTool by remember { mutableStateOf<PellaTool?>(null) }
    var arguments by remember { mutableStateOf("{}") }
    var selectedServerId by remember { mutableStateOf("") }
    var selectedServerName by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val active = accounts.firstOrNull { it.id == activeId }
    val client = remember(active?.id, active?.token) { active?.let { PellaMcpClient(it.token) } }

    fun runTool(name: String, args: JSONObject, onResult: (String) -> Unit = {}) {
        val current = client
        if (current == null) { output = "Add a Pella account first."; return }
        scope.launch {
            busy = true
            try {
                val result = withContext(Dispatchers.IO) { current.invoke(name, args) }
                output = result
                onResult(result)
                status = "Connected · action complete"
            } catch (e: Exception) {
                output = e.message ?: "Request failed."
                status = "Action failed"
            } finally { busy = false }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Purple, secondary = Cyan, background = Bg, surface = Panel,
        onBackground = MainText, onSurface = MainText
    )) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            when {
                !accepted && !terms -> WelcomeScreen { terms = true }
                !accepted -> TermsScreen(
                    onAgree = { vault.acceptTerms(); accepted = true },
                    onBack = { terms = false }
                )
                else -> Column(Modifier.fillMaxSize()) {
                    TopBar(active?.label ?: "No account") { switchAccount = true }
                    AnimatedContent(page, Modifier.weight(1f), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "page") { target ->
                        when (target) {
                            "Servers" -> ServersPage(servers, busy, output, onRefresh = {
                                runTool("list_servers", JSONObject()) { raw -> servers = parseArray(raw, "servers") }
                            }, onOpen = { server ->
                                selectedServerId = server.optString("id")
                                selectedServerName = server.optString("name", "Pella server")
                                page = "Editor"
                            })
                            "Editor" -> EditorPage(
                                selectedServerId, selectedServerName, tools, output, busy,
                                onRun = { name, args, callback -> runTool(name, args, callback) },
                                onTool = { selectedTool = it }
                            )
                            "Tools" -> ToolsPage(tools, busy) { selectedTool = it }
                            "Settings" -> SettingsPage(accounts, activeId, status, busy,
                                onAdd = { addAccount = true },
                                onConnect = {
                                    if (client == null) addAccount = true
                                    else scope.launch {
                                        busy = true
                                        try {
                                            tools = withContext(Dispatchers.IO) { client.discoverTools() }
                                            status = "Connected · " + tools.size + " tools"
                                            runTool("list_servers", JSONObject()) { raw -> servers = parseArray(raw, "servers") }
                                        } catch (e: Exception) {
                                            output = e.message ?: "Connection failed."
                                            status = "Connection failed"
                                        } finally { busy = false }
                                    }
                                },
                                onRemove = { id ->
                                    accounts = accounts.filterNot { it.id == id }
                                    vault.save(accounts)
                                    if (activeId == id) activeId = accounts.firstOrNull()?.id.orEmpty()
                                    tools = emptyList()
                                    servers = emptyList()
                                    status = "Account removed locally"
                                }
                            )
                            else -> HomePage(active?.label ?: "No account", status, servers.size, tools.size, output,
                                onServers = { page = "Servers" }, onConnect = { page = "Settings" }, onEditor = { page = "Editor" })
                        }
                    }
                    NavigationBar(containerColor = Panel) {
                        listOf(
                            "Home" to Icons.Rounded.Home,
                            "Servers" to Icons.Rounded.Dns,
                            "Editor" to Icons.Rounded.Code,
                            "Tools" to Icons.Rounded.Terminal,
                            "Settings" to Icons.Rounded.Settings
                        ).forEach { pair ->
                            NavigationBarItem(
                                selected = page == pair.first,
                                onClick = { page = pair.first },
                                icon = { Icon(pair.second, null) },
                                label = { Text(pair.first, fontSize = 9.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MainText, indicatorColor = Purple,
                                    selectedTextColor = MainText, unselectedTextColor = Muted
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    if (addAccount) AlertDialog(
        onDismissRequest = { addAccount = false },
        title = { Text("Add Pella account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Create an API key in Pella Settings. The key is encrypted on this device.", color = Muted, fontSize = 11.sp)
                OutlinedTextField(label, { label = it }, label = { Text("Account label") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("Pella API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (label.isNotBlank() && token.isNotBlank()) {
                    val item = PellaAccount(UUID.randomUUID().toString(), label.trim(), token.trim())
                    accounts = accounts + item
                    vault.save(accounts)
                    activeId = item.id
                    label = "Pella account"
                    token = ""
                    tools = emptyList()
                    servers = emptyList()
                    status = "Saved · connect to verify"
                    addAccount = false
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { addAccount = false }) { Text("Cancel") } },
        containerColor = Panel
    )

    if (switchAccount) AlertDialog(
        onDismissRequest = { switchAccount = false },
        title = { Text("Switch account") },
        text = {
            Column {
                accounts.forEach { item ->
                    TextButton(onClick = {
                        activeId = item.id
                        tools = emptyList()
                        servers = emptyList()
                        status = "Not connected"
                        output = "Switched account. Connect to sync its workspace."
                        switchAccount = false
                    }) { Text((if (item.id == activeId) "✓ " else "") + item.label) }
                }
                if (accounts.isEmpty()) Text("No accounts added yet.", color = Muted)
            }
        },
        confirmButton = { TextButton(onClick = { switchAccount = false }) { Text("Close") } },
        containerColor = Panel
    )

    selectedTool?.let { tool ->
        val needsReview = tool.name in setOf(
            "delete_files", "restore_backup", "rollback_server", "write_files", "edit_file",
            "deploy_server", "stop_server", "set_env", "send_command", "create_server"
        )
        AlertDialog(
            onDismissRequest = { selectedTool = null },
            title = { Text("Review: " + tool.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tool.description, color = Muted, fontSize = 11.sp)
                    OutlinedTextField(arguments, { arguments = it }, label = { Text("Arguments (JSON)") }, minLines = 3)
                    if (needsReview) Text("This operation may change files or service state. Check the arguments before running.", color = Color(0xFFFFC36B), fontSize = 10.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val parsed = try { JSONObject(arguments) } catch (_: Exception) { null }
                    if (parsed == null) output = "Invalid JSON arguments."
                    else {
                        selectedTool = null
                        arguments = "{}"
                        runTool(tool.name, parsed)
                    }
                }) { Text("Run") }
            },
            dismissButton = { TextButton(onClick = { selectedTool = null }) { Text("Cancel") } },
            containerColor = Panel
        )
    }
}

private fun parseArray(raw: String, key: String): List<JSONObject> {
    return try {
        val root = JSONObject(raw)
        val array = root.optJSONArray(key) ?: root.optJSONArray("items") ?: JSONArray()
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    } catch (_: Exception) {
        try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        } catch (_: Exception) { emptyList() }
    }
}

@Composable
private fun TopBar(account: String, onAccount: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Pella Dev", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MainText)
            Text("CLOUD DEVELOPMENT WORKSPACE", fontSize = 8.sp, color = Muted, letterSpacing = 1.2.sp)
        }
        Surface(color = Panel2, shape = RoundedCornerShape(14.dp), modifier = Modifier.clickable { onAccount() }) {
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AccountCircle, null, tint = Purple)
                Spacer(Modifier.width(5.dp))
                Text(account, color = MainText, fontSize = 10.sp)
                Icon(Icons.Rounded.ExpandMore, null, tint = Muted)
            }
        }
    }
}

@Composable
private fun WelcomeScreen(onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(27.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(20.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(color = Purple, shape = RoundedCornerShape(30.dp), modifier = Modifier.size(112.dp)) {
                Box(contentAlignment = Alignment.Center) { Text("P", fontSize = 72.sp, fontWeight = FontWeight.Black, color = Color.White) }
            }
            Spacer(Modifier.height(28.dp))
            Text("Pella Dev", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MainText)
            Text("One workspace. Every server.", color = Cyan, fontSize = 13.sp)
            Spacer(Modifier.height(20.dp))
            Text("Connect your Pella account, manage projects, edit files, inspect logs and deploy from one mobile-first developer workspace.", color = Muted, fontSize = 13.sp, lineHeight = 21.sp)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text("Continue") }
            Text("Terms & Services are shown before first use.", color = Muted, fontSize = 9.sp)
        }
    }
}

@Composable
private fun TermsScreen(onAgree: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(23.dp), verticalArrangement = Arrangement.SpaceBetween) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("Terms & Services", fontSize = 25.sp, fontWeight = FontWeight.Bold, color = MainText) }
            item { Text("Independent client", color = Cyan, fontWeight = FontWeight.SemiBold); Text("Pella Dev is an independent third-party client, not an official Pella product. Only connect accounts and servers you own or are authorized to manage.", color = Muted, fontSize = 12.sp, lineHeight = 19.sp) }
            item { Text("Permissions", color = MainText, fontWeight = FontWeight.SemiBold); Text("Use least-privilege API keys. Read-only access is safer for inspection. Write access can change files, deploy services and modify settings.", color = Muted, fontSize = 12.sp, lineHeight = 19.sp) }
            item { Text("Risky operations", color = MainText, fontWeight = FontWeight.SemiBold); Text("Deleting files, restoring backups and rolling back deployments may be irreversible. Review each operation before confirming. Pella MCP does not support deleting servers.", color = Muted, fontSize = 12.sp, lineHeight = 19.sp) }
            item { Text("Privacy & security", color = MainText, fontWeight = FontWeight.SemiBold); Text("API keys are stored in Android encrypted preferences and sent only to Pella's HTTPS MCP endpoint. Removing a profile clears the local copy; revoke the key in Pella Settings to invalidate it.", color = Muted, fontSize = 12.sp, lineHeight = 19.sp) }
        }
        Column {
            Button(onClick = onAgree, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("I agree & continue") }
            TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Go back") }
        }
    }
}

@Composable
private fun HomePage(account: String, status: String, serverCount: Int, toolCount: Int, output: String, onServers: () -> Unit, onConnect: () -> Unit, onEditor: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Welcome back", color = MainText, fontSize = 24.sp, fontWeight = FontWeight.Bold); Text("Your cloud workspace at a glance.", color = Muted, fontSize = 12.sp) }
        item { InfoPanel { Column(Modifier.weight(1f)) { Text(account, color = MainText, fontWeight = FontWeight.SemiBold); Text(status, color = Green, fontSize = 10.sp) }; Icon(Icons.Rounded.CloudDone, null, tint = Green) } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Stat("SERVERS", serverCount.toString(), Purple, Modifier.weight(1f)); Stat("MCP TOOLS", toolCount.toString(), Cyan, Modifier.weight(1f)) } }
        item { Text("Quick actions", color = MainText, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { QuickCard("Servers", Icons.Rounded.Dns, Modifier.weight(1f), onServers); QuickCard("Editor", Icons.Rounded.Code, Modifier.weight(1f), onEditor); QuickCard("Connect", Icons.Rounded.Link, Modifier.weight(1f), onConnect) } }
        item { Text("Latest activity", color = MainText, fontWeight = FontWeight.SemiBold) }
        item { InfoPanel { Text(output.take(700), color = Muted, fontSize = 10.sp, lineHeight = 15.sp) } }
    }
}

@Composable
private fun ServersPage(servers: List<JSONObject>, busy: Boolean, output: String, onRefresh: () -> Unit, onOpen: (JSONObject) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Your servers", color = MainText, fontSize = 23.sp, fontWeight = FontWeight.Bold); Text(servers.size.toString() + " loaded", color = Muted, fontSize = 10.sp) }
            Button(onClick = onRefresh, enabled = !busy) { if (busy) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.Refresh, null); Text("Refresh") }
        }
        Spacer(Modifier.height(10.dp))
        if (servers.isEmpty()) InfoPanel { Text(output.take(900), color = Muted, fontSize = 11.sp) }
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(servers, key = { it.optString("id") }) { server ->
                Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { onOpen(server) }) {
                    Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Dns, null, tint = Cyan)
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(server.optString("name", "Pella server"), color = MainText, fontWeight = FontWeight.SemiBold)
                            Text(server.optString("status", "Status unknown") + " · " + server.optString("id"), color = Muted, fontSize = 9.sp)
                        }
                        Icon(Icons.Rounded.ChevronRight, null, tint = Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorPage(serverId: String, serverName: String, tools: List<PellaTool>, output: String, busy: Boolean, onRun: (String, JSONObject, (String) -> Unit) -> Unit, onTool: (PellaTool) -> Unit) {
    var path by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var original by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var localOutput by remember { mutableStateOf(output) }
    Column(Modifier.fillMaxSize().padding(13.dp)) {
        Text("File workspace", color = MainText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(if (serverId.isBlank()) "Choose a server from Servers tab" else serverName + " · " + serverId, color = Muted, fontSize = 9.sp)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(path, { path = it }, modifier = Modifier.weight(1f), label = { Text("File path") }, singleLine = true)
            Spacer(Modifier.width(5.dp))
            Button(enabled = serverId.isNotBlank() && !busy, onClick = {
                onRun("list_files", JSONObject().put("server_id", serverId)) { raw -> files = parseArray(raw, "files"); localOutput = raw }
            }) { Text("Files", fontSize = 10.sp) }
        }
        if (files.isNotEmpty()) LazyColumn(Modifier.heightIn(max = 90.dp)) {
            items(files) { file ->
                TextButton(onClick = { path = file.optString("path", file.optString("name")) }) {
                    Text(file.optString("path", file.optString("name")), color = Cyan, fontSize = 10.sp)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            OutlinedButton(enabled = serverId.isNotBlank() && path.isNotBlank() && !busy, onClick = {
                onRun("read_file", JSONObject().put("server_id", serverId).put("path", path)) { raw ->
                    code = try { JSONObject(raw).optString("content", raw) } catch (_: Exception) { raw }
                    original = code
                    localOutput = "File loaded."
                }
            }) { Text("Open") }
            Button(enabled = serverId.isNotBlank() && path.isNotBlank() && code != original && !busy, onClick = {
                onRun("write_files", JSONObject().put("server_id", serverId).put("files", JSONArray().put(JSONObject().put("path", path).put("content", code)))) {
                    original = code
                    localOutput = "Save request completed."
                }
            }) { Text("Save") }
            OutlinedButton(enabled = serverId.isNotBlank() && !busy, onClick = {
                onRun("create_backup", JSONObject().put("server_id", serverId)) { localOutput = it }
            }) { Text("Backup") }
        }
        Spacer(Modifier.height(6.dp))
        Surface(color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().weight(1f)) {
            BasicTextField(
                value = code, onValueChange = { code = it },
                modifier = Modifier.fillMaxSize().padding(12.dp),
                textStyle = androidx.compose.ui.text.TextStyle(color = MainText, fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                decorationBox = { inner ->
                    Box {
                        if (code.isEmpty()) Text("Open a file to edit…", color = Muted, fontSize = 11.sp)
                        inner()
                    }
                }
            )
        }
        Text(localOutput.take(300), color = Muted, fontSize = 9.sp, maxLines = 3)
        tools.firstOrNull { it.name == "deploy_server" }?.let { deploy ->
            Button(enabled = serverId.isNotBlank() && !busy, onClick = { onTool(deploy) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.RocketLaunch, null); Text("Review & deploy")
            }
        }
    }
}

@Composable
private fun ToolsPage(tools: List<PellaTool>, busy: Boolean, onRun: (PellaTool) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("MCP tools", color = MainText, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Text(tools.size.toString() + " tools discovered from Pella", color = Muted, fontSize = 10.sp)
        Spacer(Modifier.height(8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(tools, key = { it.name }) { tool ->
                Surface(color = Panel, shape = RoundedCornerShape(13.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tool.name, color = MainText, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            Text(tool.description.take(130), color = Muted, fontSize = 9.sp, maxLines = 2)
                        }
                        TextButton(onClick = { onRun(tool) }, enabled = !busy) { Text("Run") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(accounts: List<PellaAccount>, activeId: String, status: String, busy: Boolean, onAdd: () -> Unit, onConnect: () -> Unit, onRemove: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Settings & MCP", color = MainText, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Text("Account profiles and secure connection", color = Muted, fontSize = 10.sp)
        Spacer(Modifier.height(13.dp))
        Text("ACCOUNT PROFILES", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        accounts.forEach { account ->
            InfoPanel {
                Column(Modifier.weight(1f)) {
                    Text(account.label, color = MainText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (account.id == activeId) "Active profile" else "Saved profile", color = Muted, fontSize = 9.sp)
                }
                if (account.id == activeId) Icon(Icons.Rounded.CheckCircle, null, tint = Green)
                TextButton(onClick = { onRemove(account.id) }) { Text("Remove", color = Color(0xFFFF9292), fontSize = 9.sp) }
            }
        }
        OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Rounded.Add, null); Text("Add another account") }
        Spacer(Modifier.height(16.dp))
        Text("PELLA MCP", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        InfoPanel { Column { Text(MCP_URL, color = MainText, fontSize = 10.sp); Text(status, color = Green, fontSize = 10.sp) } }
        Button(onClick = onConnect, enabled = accounts.isNotEmpty() && !busy, modifier = Modifier.fillMaxWidth()) {
            if (busy) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.Link, null)
            Spacer(Modifier.width(6.dp)); Text("Connect & sync")
        }
        Text("API-key authentication is enabled. OAuth browser login is a separate implementation milestone.", color = Muted, fontSize = 9.sp, lineHeight = 14.sp)
        Text("Removing a profile clears its local saved key. Revoke the key in Pella Settings to invalidate it.", color = Muted, fontSize = 9.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun InfoPanel(content: @Composable RowScope.() -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
private fun Stat(title: String, value: String, color: Color, modifier: Modifier) {
    Surface(color = Panel, shape = RoundedCornerShape(13.dp), modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(title, color = Muted, fontSize = 8.sp)
            Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun QuickCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(13.dp), modifier = modifier.clickable { onClick() }) {
        Column(Modifier.padding(10.dp)) {
            Icon(icon, null, tint = Purple)
            Spacer(Modifier.height(7.dp))
            Text(title, color = MainText, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
