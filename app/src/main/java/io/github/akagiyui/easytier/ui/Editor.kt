package io.github.akagiyui.easytier.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Unsaved edits stay in the activity ViewModel, never a plaintext instance-state bundle. */
class Draft(val original: Network) {
    var profile by mutableStateOf(original)
    private var raw by mutableStateOf(original.config)
    var change by mutableIntStateOf(0)
    val text = mutableStateMapOf<String, String>()
    var error by mutableStateOf("")
    var toml by mutableStateOf<String?>(null)
    var tab by mutableIntStateOf(0)
    val config
        get(): JSONObject {
            change
            return raw
        }

    val root
        get() = Node(this, "")

    fun changed() {
        change++
        error = ""
    }

    fun load(new: JSONObject) {
        new.remove("instance_id")
        raw = new
        profile = profile.copy(port = new.socksPort() ?: profile.port)
        text.clear()
        changed()
    }

    fun removeCache(path: String) {
        text.keys.toList().filter { it == path || it.startsWith("$path.") }.forEach(text::remove)
    }

    fun value() = profile.copy(json = config.toString())

    val dirty
        get() = profile != original || config.toString() != original.json
}

/** Dot paths only come from built-in controls. Unknown TOML fields are left intact. */
class Node(val d: Draft, val path: String) {
    fun key(k: String) = if (path.isBlank()) k else "$path.$k"

    fun child(k: String) = Node(d, key(k))

    private fun resolve(create: Boolean): JSONObject? {
        var node: Any = d.config
        if (path == "") return node as JSONObject
        for (k in path.split('.')) {
            node =
                when (val parent = node) {
                    is JSONObject ->
                        parent.opt(k)
                            ?: if (create) JSONObject().also { parent.put(k, it) } else return null
                    is JSONArray -> parent.opt(k.toInt()) ?: return null
                    else -> return null
                }
        }
        return node as? JSONObject
    }

    val json
        get() = resolve(false) ?: JSONObject()

    fun set(k: String, v: Any?) {
        val parent = resolve(v != null) ?: return
        if (v == null) parent.remove(k) else parent.put(k, v)
        d.changed()
    }

    fun clear(k: String) {
        d.removeCache(key(k))
        set(k, null)
    }

    fun sub(k: String) = json.optJSONObject(k)

    fun bool(k: String, default: Boolean = false) = json.optBoolean(k, default)

    fun str(k: String, fallback: String = "") = json.str(k, fallback)

    fun lines(k: String, member: String? = null): String {
        val values = json.array(k)
        if (member == null) return values.strings().joinToString("\n")
        return values.objects().joinToString("\n") { it.str(member) }
    }

    fun list(k: String, input: String, member: String? = null) {
        val entries = input.linesOfValues()
        val old =
            if (member == null) emptyMap()
            else json.array(k).objects().associateBy { it.str(member) }
        set(
            k,
            if (member == null) JSONArray(entries)
            else JSONArray(entries.map { old[it] ?: JSONObject().put(member, it) }),
        )
    }
}

@Composable
fun Field(
    label: String,
    value: String,
    placeholder: String = "",
    lines: Int = 1,
    secret: Boolean = false,
    number: Boolean = false,
    code: Boolean = false,
    change: (String) -> Unit,
) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value,
        onValueChange = change,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        placeholder =
            if (placeholder.isBlank()) null
            else {
                { Text(placeholder, color = muted, fontSize = 14.sp) }
            },
        minLines = lines,
        maxLines = if (lines == 1) 1 else if (code) Int.MAX_VALUE else maxOf(lines, 6),
        singleLine = lines == 1,
        shape = smallCorners,
        visualTransformation =
            if (secret && !show) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon =
            if (secret) {
                {
                    Symbol(if (show) IconPath.HIDE else IconPath.EYE, if (show) "隐藏" else "显示") {
                        show = !show
                    }
                }
            } else null,
        keyboardOptions =
            KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType =
                    when {
                        number -> KeyboardType.Number
                        secret || code -> KeyboardType.Password
                        else -> KeyboardType.Text
                    },
            ),
        textStyle =
            LocalTextStyle.current.copy(
                fontSize = if (code) 13.sp else 15.sp,
                lineHeight = if (code) 19.sp else 22.sp,
                fontFamily = if (code) FontFamily.Monospace else FontFamily.Default,
            ),
        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = color.outlineVariant),
    )
}

@Composable
fun Node.Input(
    k: String,
    label: String,
    hint: String = "",
    secret: Boolean = false,
    required: Boolean = false,
) {
    Field(label, str(k), hint, secret = secret) { input ->
        set(k, input.takeIf { it.isNotEmpty() || required })
    }
}

@Composable
fun Node.Number(k: String, label: String, hint: String = "") {
    val shown = d.text[key(k)] ?: str(k)
    Field(label, shown, hint, number = true) { raw ->
        if (raw.isEmpty() || raw.toLongOrNull()?.let { it >= 0 } == true) {
            d.text[key(k)] = raw
            set(k, raw.toLongOrNull())
        }
    }
}

@Composable
fun Node.Multi(
    k: String,
    label: String,
    hint: String = "",
    member: String? = null,
    rows: Int = 2,
    emptyMeansDefault: Boolean = false,
) {
    Field(label, d.text[key(k)] ?: lines(k, member), hint, lines = rows) { input ->
        d.text[key(k)] = input
        if (emptyMeansDefault && input.isBlank()) set(k, null) else list(k, input, member)
    }
}

@Composable
fun Node.Toggle(
    k: String,
    label: String,
    detail: String = "",
    default: Boolean = false,
    invert: Boolean = false,
) {
    Toggle(label, bool(k, default) xor invert, detail) { set(k, it xor invert) }
}

@Composable
fun Node.Choice(
    k: String,
    title: String,
    values: List<String>,
    labels: List<String> = values,
    default: String = values.first(),
) {
    val value = str(k, default)
    if (title.isNotBlank()) Detail(title)
    Picker(labels, values.indexOfFirst { it.equals(value, true) }) { set(k, values[it]) }
}

@Composable
fun Node.Enum(k: String, title: String, values: List<String>, first: Int = 0) {
    Detail(title)
    Picker(values, json.optInt(k, first) - first) { set(k, it + first) }
}

@Composable
fun Node.Collection(
    k: String,
    caption: String,
    make: (Int) -> JSONObject,
    body: @Composable (Node, Int) -> Unit,
) {
    val a = json.array(k)
    for (i in 0 until a.length()) {
        val item = a.getJSONObject(i)
        key(item) {
            HorizontalDivider(color = color.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Title("$caption ${i+1}", Modifier.weight(1f), 15.sp)
                Symbol(IconPath.BIN, "移除$caption") {
                    a.remove(i)
                    d.removeCache(key(k))
                    set(k, a)
                }
            }
            body(child(k).child(i.toString()), i)
        }
    }
    TextButton(onClick = { set(k, a.put(make(a.length()))) }, enabled = a.length() < 128) {
        Glyph(IconPath.PLUS, 18.dp)
        Text(" 添加$caption")
    }
}

@Composable
fun Editor(vm: AppModel, initial: Network, onSaved: () -> Unit) {
    ProtectWindow()
    val d = remember {
        vm.draft?.takeIf { it.original == initial } ?: Draft(initial).also { vm.draft = it }
    }
    val existing = vm.settings.find(initial.id) != null
    val running = vm.snapshot.rows[initial.id] != null
    var discard by remember { mutableStateOf(false) }
    var warn by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    val busy = working || vm.busy
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val tabs =
        listOf("基本", "省电", "连接策略", "路由", "本地代理", "DERP", "中继与限速", "Magic DNS", "ACL", "WireGuard")
    val leave = {
        vm.draft = null
        vm.editing = null
    }
    fun back() {
        if (!busy)
            when {
                d.toml != null -> {
                    d.toml = null
                    d.error = ""
                }
                d.dirty -> discard = true
                else -> leave()
            }
    }
    fun save(restart: Boolean) {
        focus.clearFocus()
        d.error = ""
        vm.save(d.value(), restart, { d.error = it }) {
            vm.draft = null
            onSaved()
        }
    }
    BackHandler { back() }
    Column(
        Modifier.fillMaxSize().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.widthIn(max = 800.dp)
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(IconPath.BACK, "返回", !busy) { back() }
            Title(
                if (d.toml != null) "编辑 TOML" else if (existing) "编辑网络" else "新建网络",
                Modifier.weight(1f),
                20.sp,
            )
            if (d.toml == null)
                TextButton({ warn = true }, enabled = !busy) {
                    Glyph(IconPath.CODE, 18.dp)
                    Text(" TOML")
                }
        }
        if (d.toml != null) {
            Column(
                Modifier.weight(1f)
                    .widthIn(max = 800.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Detail("含明文密钥。应用后回到表单，再保存到本机。省电和自动连接在表单中单独设置。")
                Field("EasyTier TOML", d.toml.orEmpty(), lines = 12, code = true) {
                    d.toml = it
                    d.error = ""
                }
            }
        } else {
            val scroll = rememberScrollState()
            Row(
                Modifier.widthIn(max = 800.dp)
                    .fillMaxWidth()
                    .horizontalScroll(scroll)
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabs.forEachIndexed { i, t ->
                    val selected = d.tab == i
                    FilterChip(
                        selected,
                        {
                            focus.clearFocus()
                            d.tab = i
                        },
                        { Text(t) },
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = color.primary,
                                selectedLabelColor = color.onPrimary,
                            ),
                        border =
                            FilterChipDefaults.filterChipBorder(
                                true,
                                selected,
                                borderColor = color.outlineVariant,
                            ),
                    )
                }
            }
            key(d.tab) {
                Column(
                    Modifier.weight(1f)
                        .widthIn(max = 800.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(listPadding),
                    verticalArrangement = listSpacing,
                ) {
                    when (d.tab) {
                        0 -> Basic(d)
                        1 -> Power(d)
                        2 -> Strategy(d.root.child("flags"))
                        3 -> Routing(d.root, vm.settings.mode)
                        4 -> Proxy(d, vm.settings.mode)
                        5 -> Derp(d.root)
                        6 -> Relay(d.root)
                        7 -> Dns(d.root, vm.settings.mode)
                        8 -> Acl(d.root.child("acl").child("acl_v1"))
                        9 -> Portal(d.root, vm)
                    }
                }
            }
        }
        Surface(color = color.surface) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (d.error.isNotBlank())
                    Detail(
                        d.error,
                        Modifier.widthIn(max = 800.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 7.dp),
                        color.error,
                    )
                Row(
                    Modifier.widthIn(max = 800.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    if (d.toml != null) {
                        TextButton(onClick = { back() }, enabled = !busy) { Text("取消") }
                        Action("应用到表单", IconPath.CHECK, !busy) {
                            val raw = d.toml.orEmpty()
                            working = true
                            scope.launch {
                                try {
                                    val parsed =
                                        withContext(Dispatchers.Default) { Native.parse(raw) }
                                    d.load(parsed)
                                    d.toml = null
                                } catch (e: Exception) {
                                    d.error = reason(e)
                                } finally {
                                    working = false
                                }
                            }
                        }
                    } else {
                        if (running) TextButton({ save(false) }, enabled = !busy) { Text("仅保存") }
                        else TextButton({ back() }, enabled = !busy) { Text("取消") }
                        Action(if (running) "保存并重连" else "保存", IconPath.CHECK, !busy) {
                            save(running)
                        }
                    }
                }
            }
        }
    }
    if (discard) Confirmation("放弃修改？", "这次编辑的内容尚未保存。", "放弃", { discard = false }, true) { leave() }
    if (warn)
        Confirmation("查看明文配置？", "TOML 编辑器会显示网络密钥和其他凭据。请勿在录屏或共享屏幕时使用。", "打开", { warn = false }) {
            warn = false
            working = true
            scope.launch {
                try {
                    val data = d.config.dup()
                    d.toml =
                        withContext(Dispatchers.Default) {
                            Native.request("render", JSONObject().put("config", data))
                                .getString("toml")
                        }
                    d.error = ""
                } catch (e: Exception) {
                    d.error = reason(e)
                } finally {
                    working = false
                }
            }
        }
}
