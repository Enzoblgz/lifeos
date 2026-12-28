package fr.bellenguez.lifeos

import android.net.Uri
import android.os.Build
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import org.json.JSONObject
import java.text.Normalizer

/* ===== Palette — noir & blanc OLED moderne ===== */
object Bw {
    val Black = Color(0xFF000000)
    val White = Color(0xFFFFFFFF)
    val G1 = Color(0xFF111113)
    val G2 = Color(0xFF1B1B20)
    val G3 = Color(0xFF2E2E36)
    val G4 = Color(0xFF7D7D88)
    val G5 = Color(0xFFB5B5C0)
}

object LifePalette {
    val Bg = Color(0xFF0A0A0A)
    val Surface = Color(0xFF141418)
    val SurfaceHi = Color(0xFF1D1D24)
    val Border = Color(0xFFFFFFFF).copy(alpha = 0.07f)
    val Accent = Color(0xFF3B82F6)
}

object Space {
    val xs = 4.dp
    val sm = 8.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
}

val CardBorder = BorderStroke(1.dp, LifePalette.Border)
val CardShape = RoundedCornerShape(20.dp)
val SheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

private val LifeTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        color = Bw.White
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = Bw.White
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        color = Bw.G4
    )
)

const val OATH = "Je certifie sur l'honneur avoir accompli cette tâche."

fun normalizeOath(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .lowercase()
        .replace('’', '\'')
        .replace(Regex("[.\\s]+"), " ")
        .trim()

fun oathMatches(input: String): Boolean = normalizeOath(input) == normalizeOath(OATH)

/* ===== Thème & Composants ===== */

@Composable
fun LifeOSTheme(
    useDynamicAccent: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val accent = if (useDynamicAccent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context).primary
    } else {
        LifePalette.Accent
    }

    val colorScheme = darkColorScheme(
        primary = accent,
        onPrimary = Bw.Black,
        background = LifePalette.Bg,
        onBackground = Bw.White,
        surface = LifePalette.Surface,
        onSurface = Bw.White,
        surfaceVariant = LifePalette.SurfaceHi,
        onSurfaceVariant = Bw.G5,
        outline = LifePalette.Border
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = LifeTypography,
        content = content
    )
}

@Composable
fun LifeCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = CardShape,
            color = LifePalette.Surface,
            border = CardBorder
        ) {
            Column(modifier = Modifier.padding(Space.md), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = CardShape,
            color = LifePalette.Surface,
            border = CardBorder
        ) {
            Column(modifier = Modifier.padding(Space.md), content = content)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LifeBottomSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SheetShape,
        containerColor = LifePalette.Surface,
        contentColor = Bw.White,
        dragHandle = { BottomSheetDefaults.DragHandle(color = LifePalette.Border) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg)
                .padding(bottom = Space.xl)
                .navigationBarsPadding()
                .imePadding(),
            content = content
        )
    }
}

@Composable
fun LauncherHomeLayout(
    onOpenSearch: () -> Unit,
    onQuickAdd: () -> Unit,
    headerContent: @Composable () -> Unit,
    gridContent: @Composable () -> Unit
) {
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LifePalette.Bg)
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = Space.lg)
    ) {
        Spacer(Modifier.height(Space.md))
        headerContent()

        Spacer(Modifier.height(Space.xl))

        Box(modifier = Modifier.weight(1f)) {
            gridContent()
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Space.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            Surface(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpenSearch()
                },
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                shape = RoundedCornerShape(16.dp),
                color = LifePalette.Surface,
                border = CardBorder
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Space.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = "Rechercher", tint = Bw.G4)
                    Text("Rechercher une app, note…", style = MaterialTheme.typography.bodyLarge, color = Bw.G4)
                }
            }

            FloatingActionButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onQuickAdd()
                },
                modifier = Modifier.size(52.dp),
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(0.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Ajouter")
            }
        }
    }
}

@Composable
fun bwFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Bw.White, unfocusedTextColor = Bw.White,
    focusedBorderColor = Bw.White, unfocusedBorderColor = Bw.G3,
    cursorColor = Bw.White,
    focusedContainerColor = Bw.G2, unfocusedContainerColor = Bw.G1,
    focusedLabelColor = Bw.G5, unfocusedLabelColor = Bw.G4
)

@Composable
fun Label(text: String, color: Color = Bw.G4, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        color = color,
        fontSize = 10.sp,
        letterSpacing = 2.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
    )
}

@Composable
fun BwButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    ghost: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(50)
    val bg = when {
        !enabled -> Bw.G2
        ghost -> Bw.G1
        else -> Bw.White
    }
    val fg = when {
        !enabled -> Bw.G4
        ghost -> Bw.White
        else -> Bw.Black
    }
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg, shape)
            .then(if (ghost) Modifier.border(1.dp, Bw.G3, shape) else Modifier)
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 15.dp, horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text.uppercase(),
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 2.sp,
            textAlign = TextAlign.Center
        )
    }
}

/** Un item du POURQUOI — texte, image ou vidéo (rendu en niveaux de gris). */
@Composable
fun WhyItemView(item: JSONObject, onDelete: (() -> Unit)? = null) {
    val grayscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 7.dp)
            .clip(shape)
            .background(Bw.G1, shape)
            .border(1.dp, Bw.G2, shape)
    ) {
        when (item.getString("type")) {
            "txt" -> Text(
                item.getString("text"),
                color = Bw.White,
                fontSize = 16.sp,
                lineHeight = 25.sp,
                modifier = Modifier.padding(16.dp)
            )
            "img" -> AsyncImage(
                model = Uri.parse(item.getString("uri")),
                contentDescription = null,
                colorFilter = grayscale,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth()
            )
            "vid" -> AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setVideoURI(Uri.parse(item.getString("uri")))
                        setMediaController(MediaController(ctx))
                        seekTo(1)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            )
        }
        if (onDelete != null) {
            Text(
                "SUPPRIMER",
                color = Bw.G4,
                fontSize = 9.sp,
                letterSpacing = 2.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDelete() }
                    .padding(9.dp)
            )
        }
    }
}
