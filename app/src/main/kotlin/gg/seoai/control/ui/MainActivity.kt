// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gg.seoai.control.seo
import gg.seoai.control.tools.SeoAccessibilityService
import gg.seoai.control.voice.Bubble
import gg.seoai.control.voice.Mood
import kotlinx.coroutines.launch

internal val Ink = Color(0xFF14112B)
internal val Panel = Color(0xFF211C45)
internal val PanelHi = Color(0xFF2C2558)
internal val Violet = Color(0xFF8B7CF6)
internal val VioletDeep = Color(0xFF5B4BD6)
internal val Mist = Color(0xFFE9E3FF)
internal val Sub = Color(0xFFB7AEE0)
internal val Good = Color(0xFF34D399)
internal val Danger = Color(0xFFE5484D)

enum class Screen { CHAT, ORB, ACCESS, SETTINGS }

class MainActivity : ComponentActivity() {
    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestRuntime()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Violet, background = Ink, surface = Panel, onSurface = Mist)) {
                SeoRoot()
            }
        }
    }

    private fun requestRuntime() {
        val want = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (android.os.Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        want.add(Manifest.permission.CALL_PHONE)
        want.add(Manifest.permission.SEND_SMS)
        want.add(Manifest.permission.READ_PHONE_STATE)
        askPerms.launch(want.toTypedArray())
    }
}

@Composable
private fun SeoRoot() {
    val app = LocalContext.current.seo
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf(Screen.CHAT) }
    var chatEpoch by remember { mutableStateOf(0) } // bumps on "New chat" so suggestions appear again
    val bubbles by app.controller.bubbles.collectAsState()
    val firstUser = bubbles.firstOrNull { it.fromUser }?.text

    BackHandler(enabled = screen != Screen.CHAT) { screen = Screen.CHAT }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = screen == Screen.CHAT,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(300.dp), drawerContainerColor = Panel, drawerContentColor = Mist) {
                Sidebar(
                    current = screen,
                    chatTitle = firstUser?.take(36),
                    hasChat = bubbles.isNotEmpty(),
                    onNewChat = { scope.launch { app.controller.clearHistory(); chatEpoch++; screen = Screen.CHAT; drawer.close() } },
                    onGo = { s -> screen = s; scope.launch { drawer.close() } },
                )
            }
        },
    ) {
        when (screen) {
            Screen.CHAT -> ChatScreen(
                chatEpoch = chatEpoch,
                onMenu = { scope.launch { drawer.open() } },
                onSettings = { screen = Screen.SETTINGS },
                onOpenOrb = { screen = Screen.ORB },
            )
            Screen.ORB -> OrbScreen(onMenu = { scope.launch { drawer.open() } }, onBack = { screen = Screen.CHAT })
            Screen.ACCESS -> DeviceAccessScreen(onBack = { screen = Screen.CHAT })
            Screen.SETTINGS -> SettingsScreen(onBack = { screen = Screen.CHAT })
        }
    }
}

@Composable
private fun Sidebar(
    current: Screen,
    chatTitle: String?,
    hasChat: Boolean,
    onNewChat: () -> Unit,
    onGo: (Screen) -> Unit,
) {
    Column(Modifier.fillMaxHeight().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 12.dp, vertical = 14.dp)) {
        Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(CircleShape).background(Violet), contentAlignment = Alignment.Center) { Text("S", color = Color.White, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(10.dp))
            Text("SEO AI", color = Mist, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(16.dp))
        // New chat pill, Claude-style
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).border(1.dp, Violet.copy(alpha = 0.55f), RoundedCornerShape(24.dp))
                .clickable(onClick = onNewChat).padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("＋", color = Violet, fontSize = 18.sp)
            Spacer(Modifier.width(10.dp))
            Text("New chat", color = Mist, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(18.dp))
        Text("SPACE", color = Sub, fontSize = 11.sp, letterSpacing = 1.5.sp, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp))
        NavItem("💬", "Assistant", current == Screen.CHAT) { onGo(Screen.CHAT) }
        NavItem("🟣", "Floating orb", current == Screen.ORB) { onGo(Screen.ORB) }
        NavItem("🔐", "Device access", current == Screen.ACCESS) { onGo(Screen.ACCESS) }
        NavItem("⚙️", "Settings", current == Screen.SETTINGS) { onGo(Screen.SETTINGS) }
        Spacer(Modifier.height(18.dp))
        Text("RECENTS", color = Sub, fontSize = 11.sp, letterSpacing = 1.5.sp, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp))
        if (hasChat && chatTitle != null) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PanelHi).clickable { onGo(Screen.CHAT) }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("💬", fontSize = 13.sp)
                Spacer(Modifier.width(8.dp))
                Text(chatTitle, color = Mist, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Text("No chats yet. Tap the orb or the mic to start.", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        }
        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PanelHi).padding(12.dp)) {
            Text("Voice or type", color = Mist, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text("Tap the orb and say what to do. I act on the phone and reply aloud.", color = Sub, fontSize = 12.sp)
        }
    }
}

@Composable
private fun NavItem(icon: String, label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) VioletDeep.copy(alpha = 0.45f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(icon, fontSize = 14.sp)
        Spacer(Modifier.width(10.dp))
        Text(label, color = if (selected) Mist else Mist.copy(alpha = 0.82f), fontSize = 15.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun orbMood(mood: Mood): OrbMood = when (mood) {
    Mood.IDLE -> OrbMood.Calm
    Mood.LISTENING -> OrbMood.Listening
    Mood.THINKING -> OrbMood.Thinking
    Mood.ACTING -> OrbMood.Excited
    Mood.SPEAKING -> OrbMood.Speaking
    Mood.ERROR -> OrbMood.Error
}

@Composable
private fun ChatScreen(chatEpoch: Int, onMenu: () -> Unit, onSettings: () -> Unit, onOpenOrb: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.seo
    val ui by app.controller.ui.collectAsState()
    val bubbles by app.controller.bubbles.collectAsState()
    val version by app.prefs.version.collectAsState()
    @Suppress("UNUSED_VARIABLE") val v = version
    val prefs = app.prefs
    var typed by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val overlay = Settings.canDrawOverlays(ctx)
    val accessibility = SeoAccessibilityService.enabled(ctx)
    val micOk = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val missingSetup = !(overlay && accessibility && micOk)

    Column(Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.statusBars).imePadding()) {
        // Top bar: hamburger + title + new chat + settings
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("☰", color = Mist, fontSize = 22.sp, modifier = Modifier.clickable(onClick = onMenu).padding(8.dp))
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text("SEO AI", color = Mist, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when (ui.mood) {
                        Mood.IDLE -> if (prefs.brain.let { it == "demo" }) "Assistant · demo brain" else "Assistant"
                        Mood.LISTENING -> "Listening…"
                        Mood.THINKING -> "Thinking…"
                        Mood.ACTING -> "Acting on your phone…"
                        Mood.SPEAKING -> "Speaking…"
                        Mood.ERROR -> "Something went wrong"
                    },
                    color = if (ui.mood == Mood.ERROR) Danger else Sub, fontSize = 12.sp,
                )
            }
            Text("⚙", color = Mist.copy(alpha = 0.85f), fontSize = 20.sp, modifier = Modifier.clickable(onClick = onSettings).padding(8.dp))
        }

        if (missingSetup) SetupStrip(overlay, accessibility, micOk)

        // Conversation area (max width like Claude)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (bubbles.isEmpty()) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        val mood = orbMood(ui.mood)
                        SeoOrb(mood, Modifier.size(180.dp).clickable {
                            val c = app.controller
                            if (ui.mood != Mood.IDLE) c.stopEverything() else c.startListening(autoContinue = prefs.handsFree)
                        })
                        Spacer(Modifier.height(14.dp))
                        Text(
                            when (ui.mood) {
                                Mood.LISTENING -> ui.partial.ifBlank { "Listening…" }
                                Mood.THINKING -> "Thinking…"
                                Mood.ACTING -> ui.caption.ifBlank { "Working…" }
                                Mood.SPEAKING -> ui.caption.take(140)
                                Mood.ERROR -> ui.error.ifBlank { "Something went wrong" }
                                else -> "What should I do on your phone?"
                            },
                            color = if (ui.mood == Mood.ERROR) Danger else Mist, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("Talk or type. I open apps, tap, type, read screens, search the web — and reply by voice.", color = Sub, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                        Spacer(Modifier.height(18.dp))
                        SuggestionChips(chatEpoch) { s -> app.controller.submit(s); typed = "" }
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 10.dp),
                    ) {
                        items(bubbles.size) { i -> BubbleRow(bubbles[i]) }
                    }
                    LaunchedEffect(bubbles.size) { if (bubbles.isNotEmpty()) listState.animateScrollToItem(bubbles.size - 1) }
                }

                // Composer, Claude-style rounded field with mic and send inside
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Panel).border(1.dp, if (ui.mood == Mood.LISTENING) Violet else PanelHi, RoundedCornerShape(26.dp)).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = typed, onValueChange = { typed = it }, modifier = Modifier.weight(1f),
                            placeholder = { Text(if (ui.mood == Mood.LISTENING) "Listening…" else "How can I help?", color = Sub) },
                            maxLines = 4, textStyle = androidx.compose.ui.text.TextStyle(color = Mist, fontSize = 16.sp),
                            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { if (typed.isNotBlank()) { app.controller.submit(typed); typed = "" } }),
                        )
                        if (ui.mood != Mood.IDLE) {
                            RoundBtn("■", Danger) { app.controller.stopEverything() }
                        }
                        if (typed.isNotBlank()) {
                            RoundBtn("↑", VioletDeep) { app.controller.submit(typed); typed = "" }
                        }
                        RoundBtn(if (ui.mood == Mood.LISTENING) "◉" else "🎙", if (ui.mood == Mood.LISTENING) Violet else PanelHi, fg = Mist) {
                            val c = app.controller
                            if (ui.mood != Mood.IDLE) c.stopEverything() else c.startListening(autoContinue = prefs.handsFree)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp), horizontalArrangement = Arrangement.Center) {
                        Text(
                            if (prefs.voiceReplies) "Replies are spoken aloud · ${prefs.sttEngine.let { e -> if (e == "system") "Android speech" else e }}" else "Replies are text only · ${prefs.sttEngine.let { e -> if (e == "system") "Android speech" else e }}",
                            color = Sub.copy(alpha = 0.8f), fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundBtn(symbol: String, bg: Color, fg: Color = Color.White, onClick: () -> Unit) {
    Box(Modifier.padding(start = 4.dp).size(40.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(symbol, color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BubbleRow(b: Bubble) {
    if (b.tool) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            Text("⚙ " + b.text, color = Sub, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        }
        return
    }
    if (b.fromUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(
                b.text, color = Color.White, fontSize = 15.sp,
                modifier = Modifier.fillMaxWidth(0.86f).clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).background(VioletDeep).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start, verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 3.dp).size(26.dp).clip(CircleShape).background(Violet), contentAlignment = Alignment.Center) {
                Text("S", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(8.dp))
            Text(b.text, color = Mist, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f).padding(top = 4.dp))
        }
    }
}

@Composable
private fun SuggestionChips(epoch: Int, onPick: (String) -> Unit) {
    val items = remember(epoch) {
        listOf(
            "Open Clock and start the stopwatch",
            "Search the web for today's top tech news",
            "Read what's on my screen",
            "Turn on the torch",
            "Set an alarm for 7:30 am",
            "Text 9876543210 I'll be late",
            "Go back",
            "Turn volume up",
        )
    }
    Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { s ->
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Panel).border(1.dp, PanelHi, RoundedCornerShape(16.dp))
                            .clickable { onPick(s) }.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) { Text(s, color = Mist, fontSize = 12.sp, maxLines = 2) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SetupStrip(overlay: Boolean, accessibility: Boolean, mic: Boolean) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(Panel).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Finish setup so I can act on your phone", color = Mist, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (!overlay) SetupRow("Allow 'Display over other apps' (floating orb)", false) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        if (!accessibility) SetupRow("Turn on SEO AI Accessibility (tap, type, read screen)", false) {
            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        if (!mic) SetupRow("Allow microphone", false) {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

@Composable
private fun SetupRow(label: String, done: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (done) "✓" else "○", color = if (done) Good else Violet, fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
        Text(label, color = Mist.copy(alpha = if (done) 0.6f else 1f), fontSize = 12.sp, modifier = Modifier.weight(1f))
        if (!done) Text("Open ›", color = Violet, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(onClick = onClick).padding(6.dp))
    }
}

/** Full-screen orb view, like Muse's companion screen. */
@Composable
private fun OrbScreen(onMenu: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.seo
    val ui by app.controller.ui.collectAsState()
    val bubbles by app.controller.bubbles.collectAsState()
    val prefs = app.prefs
    Column(Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("☰", color = Mist, fontSize = 22.sp, modifier = Modifier.clickable(onClick = onMenu).padding(8.dp))
            Text("Floating orb", color = Mist, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("Back to chat", color = Violet, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onBack).padding(8.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SeoOrb(orbMood(ui.mood), Modifier.size(240.dp).clickable {
                    val c = app.controller
                    if (ui.mood != Mood.IDLE) c.stopEverything() else c.startListening(autoContinue = prefs.handsFree)
                })
                Spacer(Modifier.height(16.dp))
                Text(
                    when (ui.mood) {
                        Mood.LISTENING -> ui.partial.ifBlank { "Listening…" }
                        Mood.THINKING -> "Thinking…"
                        Mood.ACTING -> ui.caption.ifBlank { "Working on it…" }
                        Mood.SPEAKING -> ui.caption.take(200)
                        Mood.ERROR -> ui.error.ifBlank { "Something went wrong" }
                        else -> "Tap the orb to talk"
                    },
                    color = if (ui.mood == Mood.ERROR) Danger else Mist, fontSize = 16.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp),
                )
                if (ui.mood == Mood.IDLE) {
                    Spacer(Modifier.height(8.dp))
                    Text("The same orb can float over other apps — turn it on in Settings.", color = Sub, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
            }
        }
        if (bubbles.isNotEmpty()) {
            LazyColumn(Modifier.fillMaxWidth().height(140.dp)) {
                items(bubbles.size) { i -> BubbleRow(bubbles[i]) }
            }
        }
        Text("Made with SEO AI · Blood helper tools included", color = Sub.copy(alpha = 0.6f), fontSize = 11.sp, modifier = Modifier.padding(12.dp))
    }
}

/** Device access checklist page, Claude-settings style. */
@Composable
private fun DeviceAccessScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.seo
    val version by app.prefs.version.collectAsState()
    @Suppress("UNUSED_VARIABLE") val v = version
    Column(Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("← Back", color = Violet, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onBack).padding(8.dp))
            Text("Device access", color = Mist, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val overlay = Settings.canDrawOverlays(ctx)
            val acc = SeoAccessibilityService.enabled(ctx)
            val mic = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            Text("Permissions the assistant uses", color = Mist, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            SetupRow("Display over other apps — floating orb", overlay) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            SetupRow("SEO AI Accessibility — tap, type, swipe, back/home, read screen", acc) {
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            SetupRow("Microphone — voice commands", mic) {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What the assistant can do once enabled", color = Mist, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            listOf(
                "Open any installed app by name",
                "Read the visible text on screen before acting",
                "Tap buttons by their text, type into fields, swipe, back/home",
                "Open URLs, place calls, send SMS, set alarms",
                "Turn the torch on/off, change volume",
                "Search the web (DuckDuckGo free, or Oxylabs if you add keys) and read pages",
            ).forEach { Text("• $it", color = Mist.copy(alpha = 0.85f), fontSize = 13.sp) }
        }
        Text("Tip: after enabling Accessibility, return here and the checklist turns green.", color = Sub, fontSize = 12.sp)
    }
}
