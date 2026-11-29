package tv.telly.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var model: AppModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlexIdentity.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        model = AppModel(applicationContext, lifecycleScope)
        setContent { Root(model) }
        model.start()
    }

    override fun onStart() {
        super.onStart()
        if (::model.isInitialized && model.phase == Phase.Ready) model.player.resume()
    }

    override fun onStop() {
        super.onStop()
        model.player.stop()
    }

    override fun onDestroy() {
        model.player.release()
        super.onDestroy()
    }
}

@Composable
fun Root(model: AppModel) {
    Box(Modifier.fillMaxSize().background(Palette.Background)) {
        when (val p = model.phase) {
            Phase.Launching -> LoadingScreen(null)
            Phase.SignIn -> SignInScreen(model)
            Phase.PickServer -> ServerScreen(model)
            is Phase.Loading -> LoadingScreen(p.message)
            Phase.Ready -> TvScreen(model)
            is Phase.Failed -> FailedScreen(model, p.message)
        }
    }
}

@Composable
fun LoadingScreen(message: String?) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Logo(56.sp)
        Gap(h = 20)
        CircularProgressIndicator(color = Palette.Accent)
        if (message != null) {
            Gap(h = 14)
            Txt(message, size = 15.sp, color = Palette.Secondary)
        }
    }
}

@Composable
fun FailedScreen(model: AppModel, message: String) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Logo(40.sp)
        Gap(h = 16)
        Txt("Something went wrong", size = 22.sp, weight = FontWeight.Bold)
        Txt(message, size = 14.sp, color = Palette.Secondary, maxLines = 3)
        Gap(h = 20)
        Column(Modifier.width(360.dp)) {
            SettingRow("Try again", chevron = false, modifier = Modifier.focusRequester(first)) { model.refreshLibrary(true) }
            Gap(h = 8)
            SettingRow("Choose another server", chevron = false) { model.changeServer() }
            Gap(h = 8)
            SettingRow("Sign out", chevron = false) { model.signOut() }
        }
    }
}

@Composable
fun SignInScreen(model: AppModel) {
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val pin = PlexTV.createPin()
                code = pin.code
                error = null
                repeat(420) {
                    delay(2000)
                    val status = PlexTV.checkPin(pin.id)
                    val t = status.authToken
                    if (!t.isNullOrEmpty()) {
                        model.signedIn(t)
                        return@LaunchedEffect
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = "Couldn't reach plex.tv. Retrying…"
                delay(4000)
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 48.dp), verticalArrangement = Arrangement.Center) {
        Logo(52.sp)
        Gap(h = 12)
        Txt("Your Plex library, as proper telly.", size = 30.sp, weight = FontWeight.Bold, maxLines = 2)
        Gap(h = 18)
        Txt("On your phone or computer, go to  plex.tv/link  and enter this code:", size = 16.sp, color = Palette.Secondary, maxLines = 2)
        Gap(h = 18)
        val c = code
        if (c == null) {
            CircularProgressIndicator(color = Palette.Accent)
        } else {
            Row {
                c.forEach { ch ->
                    Box(Modifier.padding(end = 10.dp).size(width = 56.dp, height = 72.dp).clip(RoundedCornerShape(12.dp)).background(Palette.PanelRaised), contentAlignment = Alignment.Center) {
                        Txt(ch.toString(), size = 40.sp, weight = FontWeight.Black)
                    }
                }
            }
        }
        error?.let { Gap(h = 12); Txt(it, color = Color(0xFFFF8A80)) }
    }
}

@Composable
fun ServerScreen(model: AppModel) {
    var servers by remember { mutableStateOf<List<PlexResource>?>(null) }
    var connecting by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var address by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        servers = try { PlexTV.servers(model.token ?: "") } catch (e: Exception) { emptyList() }
        delay(100)
        runCatching { first.requestFocus() }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 36.dp)) {
        Logo(36.sp)
        Gap(h = 8)
        Txt("Choose your Plex server", size = 26.sp, weight = FontWeight.Bold)
        Gap(h = 14)
        val list = servers
        if (list == null) {
            CircularProgressIndicator(color = Palette.Accent)
            return@Column
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            list.forEachIndexed { i, s ->
                item {
                    SettingRow(
                        title = s.name + if (connecting == s.clientIdentifier) "   connecting…" else "",
                        value = if (s.owned == false) "Shared with you" else "Your server",
                        modifier = if (i == 0) Modifier.focusRequester(first) else Modifier
                    ) {
                        scope.launch {
                            connecting = s.clientIdentifier
                            message = null
                            if (!model.connect(s)) message = "Couldn't reach ${s.name}. Is it switched on? You can also type its address below."
                            connecting = null
                        }
                    }
                    Gap(h = 8)
                }
            }
            if (list.isEmpty()) item { Txt("No servers found on your Plex account.", color = Palette.Secondary) }
            item {
                SectionTitle("Or type its address")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        placeholder = { Text("e.g. 192.168.1.20:32400") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Palette.Accent),
                        modifier = Modifier.width(360.dp).then(if (list.isEmpty()) Modifier.focusRequester(first) else Modifier)
                    )
                    Gap(w = 12)
                    SettingRow("Connect", chevron = false, modifier = Modifier.width(160.dp)) {
                        scope.launch {
                            connecting = "manual"
                            if (!model.connectManually(address)) message = "Nothing answered at that address."
                            connecting = null
                        }
                    }
                }
                message?.let { Gap(h = 10); Txt(it, color = Palette.Accent, maxLines = 2) }
                Gap(h = 20)
                SettingRow("Sign out of Plex", chevron = false, modifier = Modifier.width(300.dp)) { model.signOut() }
            }
        }
    }
}
