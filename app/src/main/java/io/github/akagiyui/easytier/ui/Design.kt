package io.github.akagiyui.easytier.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.model.Theme

val Accent = Color(0xff4753db)
val Mint = Color(0xff139981)
val corners = RoundedCornerShape(20.dp)
val smallCorners = RoundedCornerShape(12.dp)
val color
    @Composable get() = MaterialTheme.colorScheme
val muted
    @Composable get() = color.onSurfaceVariant
val positive
    @Composable
    get() = if (color.background.luminance() < .4f) Color(0xff59d7b8) else Color(0xff087b65)

@Composable
fun MeshTheme(theme: Theme, body: @Composable () -> Unit) {
    val night = theme == Theme.DARK || theme == Theme.SYSTEM && isSystemInDarkTheme()
    val palette =
        if (night)
            darkColorScheme(
                primary = Color(0xffadb6ff),
                onPrimary = Color(0xff18215a),
                primaryContainer = Color(0xff2c3357),
                onPrimaryContainer = Color(0xffdce0ff),
                secondaryContainer = Color(0xff353b61),
                onSecondaryContainer = Color(0xffd6ddff),
                secondary = Color(0xff69d9c1),
                surface = Color(0xff1b1e28),
                background = Color(0xff101219),
                onSurface = Color(0xffe9eafa),
                onBackground = Color(0xffe9eafa),
                surfaceVariant = Color(0xff2a2e3d),
                onSurfaceVariant = Color(0xffa6aec4),
                outline = Color(0xff626b87),
                outlineVariant = Color(0xff32384a),
                error = Color(0xffff9c9a),
            )
        else
            lightColorScheme(
                primary = Accent,
                onPrimary = Color.White,
                primaryContainer = Color(0xffebedff),
                onPrimaryContainer = Color(0xff343eb4),
                secondaryContainer = Color(0xffe8ebff),
                onSecondaryContainer = Color(0xff333ebb),
                secondary = Mint,
                background = Color(0xfff4f5fa),
                surface = Color.White,
                onBackground = Color(0xff171c30),
                onSurface = Color(0xff171c30),
                surfaceVariant = Color(0xffeff1f7),
                onSurfaceVariant = Color(0xff606a81),
                outline = Color(0xff9fa8bf),
                outlineVariant = Color(0xffe5e8f1),
                error = Color(0xffbd363d),
            )
    MaterialTheme(
        colorScheme = palette,
        shapes = Shapes(small = smallCorners, medium = RoundedCornerShape(16.dp), large = corners),
        content = body,
    )
}

enum class IconPath(val path: String) {
    QR(
        "M3 3 H10 V10 H3 Z M14 3 H21 V10 H14 Z M3 14 H10 V21 H3 Z M14 14 H17 V17 H14 Z M21 14 V17 M14 21 H17 M21 21 H20",
    ),
    HOME(
        "M3 4 Q3 3 4 3 H9 Q10 3 10 4 V12 Q10 13 9 13 H4 Q3 13 3 12 Z M14 4 Q14 3 15 3 H20 Q21 3 21 4 V8 Q21 9 20 9 H15 Q14 9 14 8 Z M3 18 Q3 17 4 17 H9 Q10 17 10 18 V20 Q10 21 9 21 H4 Q3 21 3 20 Z M14 14 Q14 13 15 13 H20 Q21 13 21 14 V20 Q21 21 20 21 H15 Q14 21 14 20 Z",
    ),
    NET("M9 3 H15 V8 H9 Z M2 16 H8 V21 H2 Z M16 16 H22 V21 H16 Z M12 8 V12 M5 16 V12 H19 V16"),
    PEERS(
        "M14 8 A4 4 0 1 1 6 8 A4 4 0 1 1 14 8 M2 20 V19 C2 13 18 13 18 19 V20 M17 4 C21 5 21 11 17 12 M19 15 Q22 16 22 20",
    ),
    LOG("M4 3 H20 V21 H4 Z M8 8 H16 M8 12 H16 M8 16 H13"),
    GEAR(
        "M9 3 L10 1.8 H14 L15 4.5 L17 5.5 L20 5 L22 9 L20 11 V13 L22 15 L20 19 L17 18.5 L15 19.5 L14 22 H10 L9 19.5 L7 18.5 L4 19 L2 15 L4 13 V11 L2 9 L4 5 L7 5.5 L9 4.5 Z M15.5 12 A3.5 3.5 0 1 1 8.5 12 A3.5 3.5 0 1 1 15.5 12",
    ),
    PLUS("M5 12 H19 M12 5 V19"),
    BACK("M19 12 H4 L11 5 M4 12 L11 19"),
    MORE("M6 12 h0.1 M12 12 h0.1 M18 12 h0.1"),
    SYNC("M3 11 A9 9 0 0 1 19 6 L21 8 V3 M21 8 H16 M21 13 A9 9 0 0 1 5 18 L3 16 V21 M3 16 H8"),
    CLOSE("M6 6 L18 18 M6 18 L18 6"),
    POWER("M12 2 V11 M6.5 5.5 A9 9 0 1 0 17.5 5.5"),
    COPY("M8 8 H21 V21 H8 Z M4 16 H3 V3 H16 V4"),
    EDIT("M4 15 L16.5 2.5 L21.5 7.5 L9 20 L3 21 Z M14 5 L19 10"),
    IMPORT("M12 2 V15 M7 10 L12 15 L17 10 M3 15 V21 H21 V15"),
    EXPORT("M12 16 V3 M7 8 L12 3 L17 8 M3 15 V21 H21 V15"),
    ARROW("M9 5 L16 12 L9 19"),
    DOWN("M5 9 L12 16 L19 9"),
    CHECK("M4 12 L10 18 L20 6"),
    BIN("M3 6 H21 M9 6 V3 H15 V6 M6 6 L7 21 H17 L18 6 M10 10 V17 M14 10 V17"),
    SHIELD("M12 2 L20 5 V11 Q20 18 12 22 Q4 18 4 11 V5 Z M8 11 L11 14 L16 9"),
    PULSE("M2 12 H6 L10 4 L14 20 L18 12 H22"),
    SEARCH("M17 10 A7 7 0 1 1 3 10 A7 7 0 1 1 17 10 M15 15 L21 21"),
    EYE("M2 12 Q12 -3 22 12 Q12 27 2 12 Z M15 12 A3 3 0 1 1 9 12 A3 3 0 1 1 15 12"),
    HIDE("M2 2 L22 22 M6 6 Q3 9 2 12 Q7 21 16 18 M9 5 Q17 3 22 12 Q21 14 19 15"),
    RX("M5 19 L19 5 M5 9 V19 H15"),
    TX("M5 19 L19 5 M9 5 H19 V15"),
    INFO("M22 12 A10 10 0 1 1 2 12 A10 10 0 1 1 22 12 M12 11 V17 M12 7 V7.3"),
    PHONE("M7 2 H17 Q19 2 19 4 V20 Q19 22 17 22 H7 Q5 22 5 20 V4 Q5 2 7 2 M11 19 H13"),
    ENERGY("M4 5 H19 V19 H4 Z M22 10 V14 M13 8 L10 12 H13 L11 16"),
    CODE("M7 6 L2 12 L7 18 M17 6 L22 12 L17 18 M14 3 L10 21"),
    WORLD("M22 12 A10 10 0 1 1 2 12 A10 10 0 1 1 22 12 M2 12 H22 M12 2 Q3 12 12 22 Q21 12 12 2"),
    LOGO(
        "M5 10 L10 5 M7 12 H17 M19 14 L14 19 M7 12 A2.5 2.5 0 1 1 2 12 A2.5 2.5 0 1 1 7 12 M14.5 3.5 A2.5 2.5 0 1 1 9.5 3.5 A2.5 2.5 0 1 1 14.5 3.5 M22 12 A2.5 2.5 0 1 1 17 12 A2.5 2.5 0 1 1 22 12 M14.5 20.5 A2.5 2.5 0 1 1 9.5 20.5 A2.5 2.5 0 1 1 14.5 20.5",
    ),
}

@Composable
fun Glyph(
    icon: IconPath,
    size: Dp = 22.dp,
    tint: Color = LocalContentColor.current,
    label: String? = null,
) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(Modifier.size(size).semantics { if (label != null) contentDescription = label }) {
        scale(this.size.minDimension / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(
                path,
                tint,
                style =
                    Stroke(
                        if (icon == IconPath.MORE) 3.6f else 1.85f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
            )
        }
    }
}

@Composable
fun Symbol(icon: IconPath, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled) { Glyph(icon, label = label) }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = corners,
        color = color.surface,
        border = BorderStroke(1.dp, color.outlineVariant.copy(.74f)),
    ) {
        Column(
            Modifier.padding(horizontal = 17.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun Title(text: String, modifier: Modifier = Modifier, size: TextUnit = 17.sp) {
    Text(
        text,
        modifier,
        fontWeight = FontWeight.SemiBold,
        fontSize = size,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Detail(text: String, modifier: Modifier = Modifier, tint: Color = muted) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 20.sp, color = tint)
}

@Composable
fun Tag(text: String, tint: Color = color.primary) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(8.dp))
            .background(tint.copy(.105f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        color = tint,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Section(text: String, side: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 3.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Title(text, Modifier.weight(1f), 16.sp)
        side?.invoke()
    }
}

@Composable
fun RowSetting(
    title: String,
    detail: String = "",
    icon: IconPath? = null,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(smallCorners)
            .clickable(enabled = enabled, onClick = action)
            .heightIn(min = 50.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Glyph(icon, 21.dp, color.primary)
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (enabled) color.onSurface else muted,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            if (detail.isNotBlank()) Detail(detail)
        }
        Glyph(IconPath.ARROW, 18.dp, muted)
    }
}

@Composable
fun Toggle(
    title: String,
    value: Boolean,
    info: String = "",
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(smallCorners)
            .clickable(enabled = enabled) { onChange(!value) }
            .heightIn(min = 50.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) color.onSurface else muted, fontSize = 15.sp)
            if (info.isNotEmpty()) Detail(info)
        }
        Switch(checked = value, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
fun Action(text: String, icon: IconPath, enabled: Boolean = true, click: () -> Unit) {
    Button(
        onClick = click,
        enabled = enabled,
        shape = smallCorners,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
    ) {
        Glyph(icon, 18.dp)
        Spacer(Modifier.width(6.dp))
        Text(text)
    }
}

@Composable
fun Confirmation(
    title: String,
    text: String,
    confirm: String,
    dismiss: () -> Unit,
    danger: Boolean = false,
    yes: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = yes) {
                Text(confirm, color = if (danger) color.error else color.primary)
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
fun Empty(icon: IconPath, title: String, info: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 42.dp, horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(60.dp).clip(corners).background(color.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, 30.dp, color.primary)
        }
        Spacer(Modifier.height(18.dp))
        Title(title)
        Spacer(Modifier.height(6.dp))
        Detail(info)
    }
}

fun copy(context: Context, value: String, sensitive: Boolean = false) {
    context
        .getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(
            ClipData.newPlainText("EasyTier", value).apply {
                if (sensitive)
                    description.extras =
                        android.os.PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
            },
        )
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}

@Composable
fun CopyText(text: String, modifier: Modifier = Modifier, tint: Color = color.primary) {
    val context = LocalContext.current
    Text(
        text,
        modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable { copy(context, text) }
            .padding(vertical = 4.dp),
        color = tint,
        fontSize = 14.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Picker(items: List<String>, selected: Int, select: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEachIndexed { i, label ->
            FilterChip(
                selected = i == selected,
                onClick = { select(i) },
                label = { Text(label, maxLines = 1) },
                shape = RoundedCornerShape(12.dp),
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = color.primary,
                        selectedLabelColor = color.onPrimary,
                    ),
                border =
                    FilterChipDefaults.filterChipBorder(
                        true,
                        i == selected,
                        borderColor = color.outlineVariant,
                    ),
            )
        }
    }
}
