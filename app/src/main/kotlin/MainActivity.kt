package app.modx.pelladev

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

private val Bg=Color(0xFF0B1020)
private val Surface=Color(0xFF151D30)
private val Surface2=Color(0xFF1C2940)
private val Accent=Color(0xFF7657F6)
private val Blue=Color(0xFF4D9BFF)
private val Green=Color(0xFF35C995)
private val Muted=Color(0xFF94A2BB)
private val MainText=Color(0xFFF2F5FF)

data class PellaAccount(val id:String,val name:String,val apiKey:String)
data class McpTool(val name:String,val description:String,val schema:JSONObject)

class SecureAccounts(context:android.content.Context) {
    private val prefs=EncryptedSharedPreferences.create(context,"pella_dev_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    fun load():List<PellaAccount> {
        val a=JSONArray(prefs.getString("accounts","[]")?:"[]")
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { PellaAccount(it.optString("id"),it.optString("name"),it.optString("key")) } }.filter { it.apiKey.isNotBlank() }
    }
    fun hasAcceptedTerms():Boolean = prefs.getBoolean("terms_accepted",false)
    fun acceptTerms() { prefs.edit().putBoolean("terms_accepted",true).apply() }
    fun save(items:List<PellaAccount>) {
        val a=JSONArray()
        items.forEach { a.put(JSONObject().put("id",it.id).put("name",it.name).put("key",it.apiKey)) }
        prefs.edit().putString("accounts",a.toString()).apply()
    }
}

class PellaMcpClient(private val apiKey:String) {
    private val http=OkHttpClient.Builder().connectTimeout(20,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS).build()
    private var session:String?=null
    private var id=0
    private val jsonType="application/json; charset=utf-8".toMediaType()
    private fun post(payload:JSONObject):JSONObject {
        val b=Request.Builder().url("https://api.pella.app/mcp")
            .header("Authorization","Bearer $apiKey")
            .header("Accept","application/json, text/event-stream")
            .header("MCP-Protocol-Version","2025-03-26")
            .post(payload.toString().toRequestBody(jsonType))
        session?.let { b.header("Mcp-Session-Id",it) }
        http.newCall(b.build()).execute().use { response ->
            if(!response.isSuccessful) throw IllegalStateException("Pella HTTP ${response.code}: ${response.body?.string()?.take(300)}")
            response.header("Mcp-Session-Id")?.let { session=it }
            val raw=response.body?.string().orEmpty()
            val data=if(raw.startsWith("event:") || raw.contains("\ndata:")) raw.lineSequence().filter{it.startsWith("data:")}.joinToString("\n"){it.removePrefix("data:").trim()} else raw
            return if(data.isBlank()) JSONObject() else JSONObject(data)
        }
    }
    private fun call(method:String,params:JSONObject=JSONObject()):JSONObject {
        id++
        val r=post(JSONObject().put("jsonrpc","2.0").put("id",id).put("method",method).put("params",params))
        r.optJSONObject("error")?.let { throw IllegalStateException(it.optString("message","MCP request failed")) }
        return r.optJSONObject("result") ?: r
    }
    fun discover():List<McpTool> {
        call("initialize",JSONObject().put("protocolVersion","2025-03-26").put("capabilities",JSONObject())
            .put("clientInfo",JSONObject().put("name","Pella Dev Android").put("version","1.0.0")))
        post(JSONObject().put("jsonrpc","2.0").put("method","notifications/initialized"))
        val a=call("tools/list").optJSONArray("tools") ?: JSONArray()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { McpTool(it.optString("name"),it.optString("description"),it.optJSONObject("inputSchema")?:JSONObject()) } }
    }
    fun run(name:String,args:JSONObject):String {
        val r=call("tools/call",JSONObject().put("name",name).put("arguments",args))
        if(r.optBoolean("isError")) throw IllegalStateException(r.toString())
        val a=r.optJSONArray("content")
        return if(a!=null) (0 until a.length()).mapNotNull{a.optJSONObject(it)?.optString("text")}.joinToString("\n") else r.toString(2)
    }
}
class MainActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); setContent { PellaDevApp(SecureAccounts(this)) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PellaDevApp(store:SecureAccounts) {
    var accounts by remember { mutableStateOf(store.load()) }
    var activeId by remember { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }
    var accepted by remember { mutableStateOf(store.hasAcceptedTerms()) }
    var showTerms by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("Home") }
    var tools by remember { mutableStateOf<List<McpTool>>(emptyList()) }
    var output by remember { mutableStateOf("Connect a Pella account to load servers and tools.") }
    var status by remember { mutableStateOf("Not connected") }
    var loading by remember { mutableStateOf(false) }
    var addDialog by remember { mutableStateOf(false) }
    var switchDialog by remember { mutableStateOf(false) }
    var selectedTool by remember { mutableStateOf<McpTool?>(null) }
    var accountName by remember { mutableStateOf("Pella account") }
    var keyText by remember { mutableStateOf("") }
    var argsText by remember { mutableStateOf("{}") }
    val scope= rememberCoroutineScope()
    val active=accounts.firstOrNull{it.id==activeId}
    val client= remember(active?.id){active?.let{PellaMcpClient(it.apiKey)}}

    MaterialTheme(colorScheme=darkColorScheme(primary=Accent,background=Bg,surface=Surface,onSurface=MainText)) {
        Surface(Modifier.fillMaxSize(),color=Bg) {
            if(!accepted) { if(showTerms) TermsScreen(onAgree={store.acceptTerms();accepted=true},onBack={showTerms=false}) else WelcomeScreen { showTerms=true } }
            else Column(Modifier.fillMaxSize()) {
                TopBar(active?.name ?: "No account",onAccount={switchDialog=true})
                AnimatedContent(page,modifier=Modifier.weight(1f),transitionSpec={fadeIn() togetherWith fadeOut()},label="screen") { current ->
                    when(current) {
                        "Servers" -> ServersScreen(output,status,loading,onRefresh={
                            if(client==null){output="Add an account first.";return@ServersScreen}
                            scope.launch { loading=true;try{output=client.run("list_servers",JSONObject());status="Connected · MCP ready"}catch(e:Exception){output=e.message?:"Request failed";status="Connection error"};loading=false }
                        },tools=tools,onTool={selectedTool=it})
                        "Editor" -> EditorScreen(client,tools,output,onTool={selectedTool=it})
                        "Settings" -> SettingsScreen(accounts,activeId,status,onAdd={addDialog=true},onConnect={
                            if(active==null){addDialog=true;return@SettingsScreen}
                            scope.launch { loading=true;try{tools=PellaMcpClient(active.apiKey).discover();status="Connected · ${tools.size} tools";output="Connected. Discovered ${tools.size} Pella MCP tools."}catch(e:Exception){status="Connection error";output=e.message?:"Connection failed"};loading=false }
                        })
                        else -> HomeScreen(active?.name?:"No account",status,tools.size,output,onServers={page="Servers"},onConnect={page="Settings"})
                    }
                }
                NavigationBar(containerColor=Surface) {
                    listOf("Home" to Icons.Rounded.Home,"Servers" to Icons.Rounded.Dns,"Editor" to Icons.Rounded.Code,"Settings" to Icons.Rounded.Settings).forEach{(name,icon)->
                        NavigationBarItem(selected=page==name,onClick={page=name},icon={Icon(icon,null)},label={Text(name,fontSize=10.sp)},colors=NavigationBarItemDefaults.colors(selectedIconColor=MainText,indicatorColor=Accent,selectedTextColor=MainText,unselectedTextColor=Muted))
                    }
                }
            }
        }
    }
    if(addDialog) AlertDialog(onDismissRequest={addDialog=false},title={Text("Add Pella account",color=MainText)},
        text={Column(verticalArrangement=Arrangement.spacedBy(9.dp)){
            OutlinedTextField(accountName,{accountName=it},label={Text("Account name")},singleLine=true)
            OutlinedTextField(keyText,{keyText=it},label={Text("Pella API key")},visualTransformation=PasswordVisualTransformation(),singleLine=true)
            Text("Create a scoped key in Pella Settings. The key is encrypted on this device.",fontSize=10.sp,color=Muted)
        }},
        confirmButton={TextButton(onClick={if(keyText.isNotBlank()&&accountName.isNotBlank()){val a=PellaAccount(UUID.randomUUID().toString(),accountName.trim(),keyText.trim());accounts=accounts+a;activeId=a.id;store.save(accounts);keyText="";accountName="Pella account";addDialog=false;tools= emptyList();status="Account added · connect to verify"}){Text("Add account")}},
        dismissButton={TextButton(onClick={addDialog=false}){Text("Cancel")}},containerColor=Surface)
    if(switchDialog) AlertDialog(onDismissRequest={switchDialog=false},title={Text("Switch account",color=MainText)},
        text={Column { accounts.forEach{a->TextButton(onClick={activeId=a.id;switchDialog=false;tools= emptyList();status="Not connected";output="Switched to ${a.name}. Connect to load its tools.")}{Text((if(a.id==activeId)"✓  " else "")+a.name,color=MainText)} } }},
        confirmButton={TextButton(onClick={switchDialog=false}){Text("Close")}},dismissButton={TextButton(onClick={switchDialog=false}){Text("Done")}},containerColor=Surface)
    selectedTool?.let{tool->AlertDialog(onDismissRequest={selectedTool=null},title={Text(tool.name,color=MainText)},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){Text(tool.description,fontSize=11.sp,color=Muted);OutlinedTextField(argsText,{argsText=it},label={Text("Arguments (JSON)")},minLines=3)}},
        confirmButton={TextButton(onClick={val t=tool;selectedTool=null;scope.launch{loading=true;try{output=client?.run(t.name,JSONObject(argsText))?:"No active account";status="Tool completed"}catch(e:Exception){output=e.message?:"Tool failed";status="Tool error"};loading=false}}){Text("Run tool")}},
        dismissButton={TextButton(onClick={selectedTool=null}){Text("Cancel")}},containerColor=Surface)}
}

@Composable
fun TopBar(account:String,onAccount:()->Unit){
    Row(Modifier.fillMaxWidth().padding(horizontal=19.dp,vertical=15.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){Text("Pella Dev",fontSize=22.sp,fontWeight=FontWeight.Bold,color=MainText);Text("CLOUD DEVELOPMENT",fontSize=9.sp,color=Muted,letterSpacing=1.4.sp)}
        Surface(color=Surface2,shape=RoundedCornerShape(13.dp),modifier=Modifier.clickable{onAccount()}){Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically){Icon(Icons.Rounded.AccountCircle,null,tint=Accent);Spacer(Modifier.width(6.dp));Text(account,fontSize=10.sp,color=MainText);Icon(Icons.Rounded.ExpandMore,null,tint=Muted)}}
    }
}
@Composable
fun WelcomeScreen(onContinue:()->Unit){
    Column(Modifier.fillMaxSize().padding(27.dp),verticalArrangement=Arrangement.SpaceBetween,horizontalAlignment=Alignment.CenterHorizontally){
        Spacer(Modifier.height(35.dp))
        Column(horizontalAlignment=Alignment.CenterHorizontally){
            Surface(color=Accent,shape=RoundedCornerShape(30.dp),modifier=Modifier.size(116.dp)){Box(contentAlignment=Alignment.Center){Text("P",fontSize=76.sp,fontWeight=FontWeight.Black,color=MainText)}}
            Spacer(Modifier.height(32.dp));Text("Pella Dev",fontSize=34.sp,fontWeight=FontWeight.Bold,color=MainText)
            Spacer(Modifier.height(9.dp));Text("Your cloud. Your code. One control center.",fontSize=13.sp,color=Muted)
            Spacer(Modifier.height(22.dp));Text("Manage Pella servers, work with project files and deploy from one beautifully crafted Android workspace.",fontSize=13.sp,color=Muted,lineHeight=21.sp)
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally){
            Button(onClick=onContinue,modifier=Modifier.fillMaxWidth().height(54.dp),shape=RoundedCornerShape(16.dp)){Text("Agree & continue")}
            Spacer(Modifier.height(10.dp));Text("By continuing, you agree to the Terms of Service and Privacy Notice.",fontSize=9.sp,color=Muted)
        }
    }
}

@Composable
fun TermsScreen(onAgree:()->Unit,onBack:()->Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp),verticalArrangement=Arrangement.SpaceBetween) {
        Column {
            Text("Terms & Services",fontSize=25.sp,fontWeight=FontWeight.Bold,color=MainText)
            Spacer(Modifier.height(12.dp))
            Text("Before connecting Pella",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=Blue)
            Spacer(Modifier.height(8.dp))
            Text("Pella Dev is an independent client for managing resources through Pella's official MCP service. You remain responsible for the servers and files you manage.",fontSize=12.sp,color=Muted,lineHeight=19.sp)
            Spacer(Modifier.height(12.dp))
            Text("Account access",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=MainText)
            Text("Only connect accounts you own or are authorized to manage. Review permissions before creating an API key. Use least-privilege keys and revoke them if exposed.",fontSize=12.sp,color=Muted,lineHeight=19.sp)
            Spacer(Modifier.height(12.dp))
            Text("Files and deployments",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=MainText)
            Text("File changes and deployments can affect live services. Review changes before saving or deploying. Back up important files before risky edits. Pella may limit actions based on your account permissions.",fontSize=12.sp,color=Muted,lineHeight=19.sp)
            Spacer(Modifier.height(12.dp))
            Text("Privacy",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=MainText)
            Text("Your API key is stored in encrypted local app storage and sent to the official Pella MCP endpoint to authenticate requests. Do not share your key or screenshots containing it.",fontSize=12.sp,color=Muted,lineHeight=19.sp)
        }
        Column {
            Button(onClick=onAgree,modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(15.dp)){Text("I agree & continue")}
            TextButton(onClick=onBack,modifier=Modifier.align(Alignment.CenterHorizontally)){Text("Go back")}
        }
    }
}

@Composable
fun HomeScreen(account:String,status:String,count:Int,output:String,onServers:()->Unit,onConnect:()->Unit){
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(19.dp),verticalArrangement=Arrangement.spacedBy(13.dp)){
        item{Text("Good morning, MODx",fontSize=22.sp,fontWeight=FontWeight.Bold,color=MainText);Text("Your infrastructure at a glance.",fontSize=12.sp,color=Muted)}
        item{Panel{Icon(Icons.Rounded.CloudDone,null,tint=Green);Spacer(Modifier.width(9.dp));Column(Modifier.weight(1f)){Text(account,color=MainText,fontWeight=FontWeight.SemiBold);Text(status,color=Muted,fontSize=10.sp)};Text("ACTIVE",color=Green,fontSize=9.sp)}}
        item{Row(horizontalArrangement=Arrangement.spacedBy(9.dp)){StatCard("MCP TOOLS",count.toString(),Accent,Modifier.weight(1f));StatCard("ACCOUNTS",account.let{"1+"},Blue,Modifier.weight(1f));StatCard("STATUS",if(status.startsWith("Connected"))"READY" else "IDLE",Green,Modifier.weight(1f))}}
        item{Text("Quick actions",fontSize=17.sp,fontWeight=FontWeight.Bold,color=MainText)}
        item{Row(horizontalArrangement=Arrangement.spacedBy(9.dp)){ActionCard("View servers",Icons.Rounded.Dns,Modifier.weight(1f),onServers);ActionCard("Connect MCP",Icons.Rounded.Link,Modifier.weight(1f),onConnect)}}
        item{Text("Latest response",fontSize=15.sp,fontWeight=FontWeight.Bold,color=MainText)}
        item{Panel{Text(output.take(700),fontSize=10.sp,color=Muted,lineHeight=16.sp)}}
    }
}
@Composable
fun ServersScreen(output:String,status:String,loading:Boolean,onRefresh:()->Unit,tools:List<McpTool>,onTool:(McpTool)->Unit){
    Column(Modifier.fillMaxSize().padding(17.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Servers",fontSize=23.sp,fontWeight=FontWeight.Bold,color=MainText);Text(status,fontSize=10.sp,color=Muted)};Button(onClick=onRefresh,enabled=!loading){if(loading)CircularProgressIndicator(Modifier.size(15.dp),strokeWidth=2.dp) else Icon(Icons.Rounded.Refresh,null);Text("Refresh")}}
        Spacer(Modifier.height(12.dp));Text("Pella MCP response",fontSize=12.sp,color=MainText,fontWeight=FontWeight.SemiBold)
        Surface(color=Surface,shape=RoundedCornerShape(15.dp),modifier=Modifier.fillMaxWidth().weight(1f)){Column(Modifier.padding(12.dp)){Text(output.take(10000),fontSize=10.sp,color=Muted,lineHeight=15.sp)}}
        Spacer(Modifier.height(7.dp));Text("Quick server actions",fontSize=12.sp,color=MainText)
        Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){tools.filter{it.name in listOf("get_server","create_server","deploy_server","stop_server","list_files")}.take(4).forEach{AssistChip(onClick={onTool(it)},label={Text(it.name,fontSize=8.sp)})}}
    }
}

@Composable
fun EditorScreen(client:PellaMcpClient?,tools:List<McpTool>,output:String,onTool:(McpTool)->Unit) {
    var serverId by remember { mutableStateOf("") }
    var filePath by remember { mutableStateOf("main.py") }
    var source by remember { mutableStateOf("") }
    var response by remember { mutableStateOf(output) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    fun execute(name:String,args:JSONObject,onResult:(String)->Unit={}) {
        if(client==null || serverId.isBlank()) { response="Connect Pella and enter a server ID first."; return }
        scope.launch {
            busy=true
            try { val result=client.run(name,args);response=result;onResult(result) }
            catch(e:Exception) { response=e.message ?: "Request failed" }
            busy=false
        }
    }
    Column(Modifier.fillMaxSize().padding(15.dp)) {
        Text("File workspace",fontSize=22.sp,fontWeight=FontWeight.Bold,color=MainText)
        Text("Browse, read and edit files on a Pella server.",fontSize=10.sp,color=Muted)
        Spacer(Modifier.height(9.dp))
        OutlinedTextField(value=serverId,onValueChange={serverId=it},modifier=Modifier.fillMaxWidth(),label={Text("Pella server ID")},singleLine=true)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment=Alignment.CenterVertically) {
            OutlinedTextField(value=filePath,onValueChange={filePath=it},modifier=Modifier.weight(1f),label={Text("File path")},singleLine=true)
            Spacer(Modifier.width(6.dp))
            Button(onClick={execute("list_files",JSONObject().put("server_id",serverId))},enabled=!busy){Text("Files",fontSize=10.sp)}
        }
        Spacer(Modifier.height(7.dp))
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick={execute("read_file",JSONObject().put("server_id",serverId).put("path",filePath)){raw->
                source=try { JSONObject(raw).optString("content",raw) } catch(_:Exception) { raw }
            }},enabled=!busy){Text("Open")}
            Button(onClick={execute("write_files",JSONObject().put("server_id",serverId).put("files",JSONArray().put(JSONObject().put("path",filePath).put("content",source))))},enabled=!busy){Text("Save")}
            OutlinedButton(onClick={execute("deploy_server",JSONObject().put("server_id",serverId))},enabled=!busy){Text("Deploy")}
        }
        Spacer(Modifier.height(7.dp))
        OutlinedTextField(value=source,onValueChange={source=it},modifier=Modifier.fillMaxWidth().weight(1f),label={Text("Code editor · plain text")},textStyle=TextStyle(fontFamily=FontFamily.Monospace,fontSize=11.sp,color=MainText),minLines=8)
        Spacer(Modifier.height(6.dp))
        Text(if(busy)"Working…" else "Last result",fontSize=10.sp,fontWeight=FontWeight.SemiBold,color=Blue)
        Surface(color=Surface,shape=RoundedCornerShape(10.dp),modifier=Modifier.fillMaxWidth().heightIn(max=78.dp)){Text(response.take(800),Modifier.padding(8.dp),fontSize=9.sp,color=Muted,lineHeight=13.sp)}
        if(tools.isNotEmpty()) {
            Spacer(Modifier.height(5.dp))
            Text("Advanced MCP tools",fontSize=10.sp,color=MainText,fontWeight=FontWeight.SemiBold)
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                tools.filter{it.name !in listOf("list_files","read_file","write_files","deploy_server")}.take(3).forEach { AssistChip(onClick={onTool(it)},label={Text(it.name,fontSize=8.sp)}) }
            }
        }
    }
}

@Composable
fun ToolsScreen(tools:List<McpTool>,output:String,onTool:(McpTool)->Unit){
    Column(Modifier.fillMaxSize().padding(17.dp)){Text("Developer tools",fontSize=23.sp,fontWeight=FontWeight.Bold,color=MainText);Text("${tools.size} tools discovered from Pella MCP",fontSize=10.sp,color=Muted);Spacer(Modifier.height(8.dp))
        if(tools.isEmpty())Text("Connect an account in Settings to discover tools.",color=Muted,fontSize=12.sp)
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)){items(tools,key={it.name}){tool->Panel{Column(Modifier.weight(1f)){Text(tool.name,fontSize=12.sp,color=MainText,fontWeight=FontWeight.SemiBold);Text(tool.description.take(110),fontSize=9.sp,color=Muted,maxLines=2)};TextButton(onClick={onTool(tool)}){Text("Run")}}}}
        Text("Last output",fontSize=12.sp,color=MainText);Panel{Text(output.take(500),fontSize=9.sp,color=Muted)}
    }
}
@Composable
fun SettingsScreen(accounts:List<PellaAccount>,activeId:String,status:String,onAdd:()->Unit,onConnect:()->Unit){
    Column(Modifier.fillMaxSize().padding(17.dp)){Text("Settings & MCP",fontSize=23.sp,fontWeight=FontWeight.Bold,color=MainText);Text("Manage accounts and connections",fontSize=10.sp,color=Muted);Spacer(Modifier.height(14.dp));Text("ACCOUNTS",fontSize=9.sp,color=Muted,fontWeight=FontWeight.Bold)
        accounts.forEach{a->Panel{Icon(Icons.Rounded.AccountCircle,null,tint=Accent);Spacer(Modifier.width(8.dp));Column(Modifier.weight(1f)){Text(a.name,fontSize=12.sp,color=MainText,fontWeight=FontWeight.SemiBold);Text(if(a.id==activeId)"Active account" else "Saved account",fontSize=9.sp,color=Muted)};if(a.id==activeId)Icon(Icons.Rounded.CheckCircle,null,tint=Green)}}
        OutlinedButton(onClick=onAdd,modifier=Modifier.fillMaxWidth()){Icon(Icons.Rounded.Add,null);Text("Add another account")}
        Spacer(Modifier.height(18.dp));Text("MCP CONNECTION",fontSize=9.sp,color=Muted,fontWeight=FontWeight.Bold)
        Panel{Column{Text("https://api.pella.app/mcp",fontSize=11.sp,color=MainText,fontWeight=FontWeight.SemiBold);Text("Official Pella remote MCP · Bearer token",fontSize=9.sp,color=Muted);Text(status,fontSize=10.sp,color=Green)}}
        Button(onClick=onConnect,modifier=Modifier.fillMaxWidth()){Icon(Icons.Rounded.Link,null);Spacer(Modifier.width(7.dp));Text("Connect & discover tools")}
        Spacer(Modifier.height(10.dp));Text("Credentials are encrypted locally. Use scoped API keys and revoke keys you no longer need.",fontSize=9.sp,color=Muted,lineHeight=14.sp)
        Text("Pella MCP does not expose server deletion or environment-variable values.",fontSize=9.sp,color=Muted)
    }
}
@Composable
fun Panel(content:@Composable RowScope.()->Unit){Surface(color=Surface,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()){Row(Modifier.padding(13.dp),verticalAlignment=Alignment.CenterVertically,content=content)}}
@Composable
fun StatCard(title:String,value:String,color:Color,modifier:Modifier=Modifier){Surface(color=Surface,shape=RoundedCornerShape(14.dp),modifier=modifier){Column(Modifier.padding(11.dp)){Text(title,fontSize=8.sp,color=Muted);Text(value,fontSize=20.sp,fontWeight=FontWeight.Bold,color=color)}}}
@Composable
fun ActionCard(title:String,icon:androidx.compose.ui.graphics.vector.ImageVector,modifier:Modifier,onClick:()->Unit){Surface(color=Surface,shape=RoundedCornerShape(15.dp),modifier=modifier.clickable{onClick()}){Column(Modifier.padding(13.dp)){Icon(icon,null,tint=Accent);Spacer(Modifier.height(8.dp));Text(title,fontSize=11.sp,color=MainText,fontWeight=FontWeight.SemiBold)}}}
