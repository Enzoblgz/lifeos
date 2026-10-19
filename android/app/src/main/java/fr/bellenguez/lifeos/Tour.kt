package fr.bellenguez.lifeos

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * VISITE GUIDÉE — on apprend LifeOS SUR LifeOS, pas sur des diapos.
 *
 * Trois formes de pas, mêlées pour éviter le tunnel de texte :
 *  - SPOT  : un voile perce un trou autour d'un VRAI élément de l'accueil, bulle à côté ;
 *  - CARD  : une carte plein écran pour ce qui demande une vraie explication (le NN, le
 *            verrou, le calendrier, les notes), avec une mini-maquette dessinée ;
 *  - DO    : l'utilisateur AGIT — il crée son premier bloc, pour de vrai, dans son planning.
 *
 * Le pas DO est le cœur : à la fin de la visite la journée n'est plus vide, l'accueil
 * affiche quelque chose, et « entrer en focus » a un sens. Une visite qui se termine sur
 * un écran vide ne convainc personne.
 */
class TourState {
    val targets: SnapshotStateMap<String, Rect> = mutableStateMapOf()
}

/** LifeOS est-il l'écran d'accueil par défaut ? */
fun isDefaultHome(ctx: android.content.Context): Boolean {
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_HOME)
    val res = ctx.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
    return res?.activityInfo?.packageName == ctx.packageName
}

/** Ouvre le sélecteur d'écran d'accueil ; repli sur les réglages généraux si indisponible. */
private fun openHomeSettings(ctx: android.content.Context) {
    try {
        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_HOME_SETTINGS))
    } catch (_: Exception) {
        try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
    }
}

/** Enregistre la position à l'écran d'un élément pour que la visite puisse le cibler. */
fun Modifier.tourAnchor(state: TourState, id: String): Modifier =
    this.onGloballyPositioned { state.targets[id] = it.boundsInRoot() }

private enum class Kind { INTRO, SPOT, CARD, DO_BLOCK, PERMS, HOME, FINAL }

/** `art` : petite maquette dessinée sous le texte, pour montrer au lieu de décrire. */
private enum class Art { NONE, BLOCK_NN, MONTH, NOTE, LOCK, HOLD, WIDGET, PENCIL }

private data class Step(
    val kind: Kind,
    val anchor: String? = null,
    val title: String = "",
    val body: String = "",
    val art: Art = Art.NONE
)

private val steps = listOf(

    Step(Kind.INTRO, title = "BIENVENUE\nDANS LIFEOS.",
        body = "Ton téléphone t'obéit, pas l'inverse.\n\n" +
            "LifeOS remplace ton écran d'accueil par un cockpit nu : l'heure, ce que tu as " +
            "à faire maintenant, rien d'autre. Et quand tu décides de bosser, il verrouille " +
            "le téléphone sur ta tâche.\n\n" +
            "On va tout voir en quatre minutes et tu repartiras avec ta journée déjà planifiée."),

    Step(Kind.CARD, title = "COMMENT C'EST\nCONSTRUIT.",
        body = "Trois choses à retenir, c'est tout :\n\n" +
            "1 · L'ACCUEIL — l'heure, ton bloc du moment, tes blocs du jour à cocher.\n\n" +
            "2 · CINQ SECTIONS en bas — PLAN, NOTES, PQ?, APPS, STREAK. Tout est là.\n\n" +
            "3 · LE VERROU — pendant un bloc en focus, les autres apps sont fermées.\n\n" +
            "On commence par remplir ta journée."),

    Step(Kind.SPOT, anchor = "nav_plan", title = "PLAN — TON CALENDRIER",
        body = "C'est ici que tu planifies : une grille du mois, et sous chaque jour la liste " +
            "de tes blocs. Tu y ajoutes une heure, un nom, et c'est parti."),

    Step(Kind.CARD, title = "LE CALENDRIER,\nEN CLAIR.", art = Art.MONTH,
        body = "Un point sous un jour = tu as quelque chose ce jour-là. Touche un jour pour " +
            "voir sa liste, appui long sur un bloc pour le modifier.\n\n" +
            "Un bloc peut se répéter, et tu choisis exactement comment : tous les jours, " +
            "toutes les 2 semaines, tous les 3 mois… et pour une répétition hebdomadaire, " +
            "les jours précis — lundi, mercredi et vendredi par exemple. Comme sur Google " +
            "Agenda.\n\n" +
            "Sur un bloc qui se répète, LifeOS demande toujours si tu changes cette " +
            "occurrence ou toute la série.\n\n" +
            "Tu peux aussi afficher tes agendas Google, Samsung ou Outlook : ils apparaissent " +
            "en gris parmi tes blocs, en lecture seule."),

    Step(Kind.DO_BLOCK, title = "CRÉE TON\nPREMIER BLOC.",
        body = "Un bloc, c'est une intention à une heure. Donne-lui un nom et une heure, " +
            "puis ajoute-le. Ajoutes-en autant que tu veux.\n\n" +
            "Pour l'heure, mets toujours deux chiffres : écris 07 et non 7, sinon LifeOS " +
            "risque de mal la lire."),

    Step(Kind.CARD, title = "LE PRINCIPE NN.", art = Art.BLOCK_NN,
        body = "NN = NON NÉGOCIABLE. C'est le cœur de LifeOS.\n\n" +
            "Un bloc normal, tu le fais si tu peux. Un bloc NN, tu le fais, point. C'est " +
            "l'engagement que tu prends avec toi-même.\n\n" +
            "Ta journée compte comme complète quand tous tes NN sont cochés. Attention : " +
            "au moins un bloc NN doit être planifié chaque jour. Si aucun NN n'est planifié " +
            "dans la journée ou s'il en reste un non coché à minuit, ta streak retombe à zéro.\n\n" +
            "Il est conseillé d'en mettre peu, par exemple deux ou trois par jour, sinon ça " +
            "ne veut plus rien dire."),

    Step(Kind.SPOT, anchor = "today", title = "TES BLOCS DU JOUR",
        body = "Ton bloc est là. Touche la case pour le cocher quand c'est fait — la barre " +
            "au-dessus se remplit. Appui long sur un bloc : le reporter à demain ou le modifier."),

    Step(Kind.CARD, title = "L'APPUI LONG,\nÀ RETENIR.", art = Art.HOLD,
        body = "Un geste ouvre tout dans LifeOS : garder le doigt appuyé une seconde.\n\n" +
            "Rien n'est marqué à l'écran — c'est volontaire, l'interface reste nue. Mais " +
            "sans ce geste tu ne peux presque rien modifier.\n\n" +
            "Essaie dès la fin de la visite : appuie longtemps sur un de tes blocs."),

    Step(Kind.CARD, title = "OÙ ÇA MARCHE.",
        body = "APPUI LONG SUR…\n\n" +
            "· un bloc de l'accueil → le modifier, ou le reporter à demain\n\n" +
            "· un événement du PLAN → changer son heure, son nom, son NN, sa répétition\n\n" +
            "· une app dans APPS → l'épingler à l'accueil, la ranger dans un dossier, " +
            "l'autoriser pendant le focus, la désinstaller\n\n" +
            "· une app épinglée sur l'accueil → le même menu, directement\n\n" +
            "· une note → l'épingler, l'archiver, la jeter\n\n" +
            "· un dossier de l'accueil → le supprimer"),

    Step(Kind.SPOT, anchor = "now", title = "TA TÂCHE DU MOMENT",
        body = "En haut, LifeOS affiche toujours le bloc à faire maintenant. C'est la seule " +
            "chose que tu dois regarder."),

    Step(Kind.SPOT, anchor = "focus_btn", title = "ENTRER EN FOCUS",
        body = "Ce bouton verrouille le téléphone sur ce bloc. Touche-le quand tu t'y mets " +
            "vraiment — pas maintenant, on finit la visite d'abord."),

    Step(Kind.CARD, title = "LE VERROU.", art = Art.LOCK,
        body = "Pendant un focus, le téléphone ne sert qu'à ça. Tu ouvres une autre app ? " +
            "LifeOS te ramène en moins d'une seconde, et compte la fuite.\n\n" +
            "Pour déverrouiller avant la fin, il faut recopier à la main :\n" +
            "« Je certifie sur l'honneur avoir accompli cette tâche. »\n\n" +
            "Assez pénible pour que tu ne le fasses pas par réflexe."),

    Step(Kind.SPOT, anchor = "nav_apps", title = "APPS",
        body = "Toutes tes apps sont ici, avec une recherche. Appui long sur l'une d'elles : " +
            "l'épingler à l'accueil, la ranger dans un dossier, ou l'autoriser pendant le " +
            "focus. Autorises-en très peu."),

    Step(Kind.CARD, title = "LES WIDGETS.", art = Art.WIDGET,
        body = "Tu peux poser n'importe quel widget Android sur ton accueil : tes cartes " +
            "Anki du jour, la météo, ton lecteur de musique.\n\n" +
            "Sous WIDGETS, touche + AJOUTER. Tu cherches d'abord l'APP, tu la touches, puis " +
            "tu choisis lequel de ses widgets tu veux — la taille qu'il prendra est écrite " +
            "à côté (4×2 = 4 colonnes sur 2 lignes)."),

    Step(Kind.CARD, title = "LE CRAYON ✎.", art = Art.PENCIL,
        body = "C'est le petit carré en haut à droite de chaque widget. Presque personne ne " +
            "le remarque, et pourtant c'est lui qui ouvre l'édition.\n\n" +
            "Touche-le : une barre apparaît sous la grille.\n\n" +
            "· ← → ↑ ↓ déplacent le widget\n" +
            "· L− L+ changent sa largeur\n" +
            "· H− H+ changent sa hauteur\n\n" +
            "Le widget bouge sous tes yeux à chaque appui. RETIRER l'enlève de l'accueil, " +
            "OK referme l'édition."),

    Step(Kind.SPOT, anchor = "nav_notes", title = "NOTES — CAPTURE TOUT",
        body = "Une idée, une liste de course, quelque chose dont tu dois te souvenir : " +
            "tout se met ici."),

    Step(Kind.CARD, title = "LES NOTES.", art = Art.NOTE,
        body = "Écris du texte, coche des listes, ajoute une photo, un dessin au doigt ou un " +
            "mémo vocal. Appui long sur une note : l'épingler, l'archiver, la jeter.\n\n" +
            "La corbeille garde tout 30 jours — rien ne se perd par accident.\n\n" +
            "Tes notes se synchronisent : tu les retrouves sur ton ordinateur, dans le " +
            "navigateur, avec leurs photos."),

    Step(Kind.SPOT, anchor = "streak", title = "TA STREAK",
        body = "Le nombre de jours d'affilée où tu as tenu tous tes NN. Il faut au moins un NN " +
            "planifié et coché chaque jour : si aucun NN n'est planifié dans la journée ou si " +
            "un jour est raté, elle retombe à zéro. Pas d'excuse, pas de négociation."),

    Step(Kind.PERMS, title = "LE VERROU A\nBESOIN DE TOI.",
        body = "Android protège ces trois réglages : sans eux, LifeOS ne peut pas fermer les " +
            "autres apps ni te rappeler tes blocs. Ça prend trente secondes."),

    Step(Kind.HOME, title = "LIFEOS DEVIENT\nTON ACCUEIL.",
        body = "La dernière étape, et la plus importante : mets LifeOS comme écran d'accueil. " +
            "Le bouton home ramènera toujours à ton cockpit au lieu de ta grille d'icônes.\n\n" +
            "Sans ça, LifeOS reste une app parmi d'autres — et il n'a plus aucun intérêt."),

    Step(Kind.FINAL, title = "À TOI.",
        body = "Ta journée est planifiée, le verrou est prêt.\n\n" +
            "Une seule règle à retenir : planifie et coche au moins un NN, tous les jours.")
)

@Composable
fun TourOverlay(
    state: TourState,
    onOpenPlan: () -> Unit,
    onFinish: () -> Unit,
    onDataChanged: () -> Unit = {}
) {
    val ctx = LocalContext.current
    var i by rememberSaveable { mutableIntStateOf(0) }
    var probe by remember { mutableIntStateOf(0) } // relit permissions/launcher au retour des réglages
    LaunchedEffect(i) { probe++ }

    val step = steps[i]
    val rect = step.anchor?.let { state.targets[it] }
    val advance: () -> Unit = { if (i < steps.lastIndex) i++ else onFinish() }
    val back: () -> Unit = { if (i > 0) i-- }

    // Un SPOT dont la cible n'existe pas encore (pas de bloc → pas de bouton focus) ne doit
    // pas bloquer la visite : on l'enjambe.
    LaunchedEffect(i, rect) {
        if (step.kind == Kind.SPOT && rect == null) advance()
    }

    Box(
        Modifier
            .fillMaxSize()
            // avale les taps vers le launcher ; sur les étapes « explication », un tap avance
            .pointerInput(i) {
                detectTapGestures { if (step.kind == Kind.INTRO || step.kind == Kind.SPOT) advance() }
            }
    ) {
        // 1) le voile — troué autour de la cible pour une étape SPOT, plein sinon
        Canvas(Modifier.fillMaxSize()) {
            val scrim = Bw.Black.copy(alpha = if (step.kind == Kind.SPOT) 0.88f else 0.96f)
            if (step.kind == Kind.SPOT && rect != null) {
                val pad = 8.dp.toPx()
                val l = (rect.left - pad).coerceAtLeast(0f)
                val t = (rect.top - pad).coerceAtLeast(0f)
                val r = (rect.right + pad).coerceAtMost(size.width)
                val b = (rect.bottom + pad).coerceAtMost(size.height)
                drawRect(scrim, Offset(0f, 0f), Size(size.width, t))
                drawRect(scrim, Offset(0f, b), Size(size.width, (size.height - b).coerceAtLeast(0f)))
                drawRect(scrim, Offset(0f, t), Size(l, (b - t).coerceAtLeast(0f)))
                drawRect(scrim, Offset(r, t), Size((size.width - r).coerceAtLeast(0f), (b - t).coerceAtLeast(0f)))
                drawRect(Bw.White, Offset(l, t), Size((r - l).coerceAtLeast(0f), (b - t).coerceAtLeast(0f)), style = Stroke(width = 2.dp.toPx()))
            } else {
                drawRect(scrim, Offset(0f, 0f), Size(size.width, size.height))
            }
        }

        // 2) la bulle / la carte
        if (step.kind == Kind.SPOT && rect != null) {
            SpotBubble(rect, step, i, onNext = advance, onBack = back, onSkip = onFinish)
        } else {
            CenterCard(
                step = step, index = i, ctx = ctx, probe = probe,
                onNext = advance, onBack = back, onSkip = onFinish,
                onOpenPlan = onOpenPlan, onFinish = onFinish, onDataChanged = onDataChanged
            )
        }
    }
}

/** Bulle d'explication posée près de l'élément mis en évidence, sans jamais sortir de l'écran. */
@Composable
private fun SpotBubble(
    rect: Rect, step: Step, index: Int,
    onNext: () -> Unit, onBack: () -> Unit, onSkip: () -> Unit
) {
    val density = LocalDensity.current
    val screenH = LocalConfiguration.current.screenHeightDp
    val bottomDp = with(density) { rect.bottom.toDp() }.value
    val topDp = with(density) { rect.top.toDp() }.value
    // sous la cible si elle est haute, au-dessus sinon — et toujours dans l'écran
    val below = bottomDp < screenH * 0.55f
    val raw = if (below) bottomDp + 16f else topDp - 250f
    val yDp = raw.coerceIn(70f, (screenH - 260).toFloat())

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .offset(y = yDp.dp)
    ) {
        Column(
            Modifier
                .widthIn(max = 380.dp)
                .background(Bw.G1)
                .border(1.dp, Bw.White)
                .padding(18.dp)
        ) {
            Progress(index)
            Spacer(Modifier.height(10.dp))
            Text(step.title, color = Bw.White, fontSize = 15.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
            Spacer(Modifier.height(8.dp))
            Text(step.body, color = Bw.G5, fontSize = 13.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Un tap n'importe où fait avancer : il faut donc toujours pouvoir revenir,
                // sinon une étape sautée par mégarde est perdue.
                Text(
                    "←",
                    color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .border(1.dp, Bw.G3)
                        .clickableNoRipple(onBack)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
                Text(
                    "PASSER",
                    color = Bw.G4, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .border(1.dp, Bw.G3)
                        .clickableNoRipple(onSkip)
                        .padding(vertical = 12.dp),
                )
                Text(
                    "SUIVANT",
                    color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .background(Bw.White)
                        .clickableNoRipple(onNext)
                        .padding(vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun CenterCard(
    step: Step, index: Int, ctx: android.content.Context, probe: Int,
    onNext: () -> Unit, onBack: () -> Unit, onSkip: () -> Unit,
    onOpenPlan: () -> Unit, onFinish: () -> Unit, onDataChanged: () -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Progress(index)
        Spacer(Modifier.height(16.dp))
        Text(
            step.title, color = Bw.White,
            fontSize = if (step.kind == Kind.INTRO) 34.sp else 28.sp,
            fontWeight = FontWeight.Black,
            lineHeight = if (step.kind == Kind.INTRO) 38.sp else 32.sp
        )
        Spacer(Modifier.height(16.dp))
        Text(step.body, color = Bw.G5, fontSize = 14.sp, lineHeight = 22.sp)

        if (step.art != Art.NONE) {
            Spacer(Modifier.height(18.dp))
            TourArt(step.art)
        }
        Spacer(Modifier.height(24.dp))

        when (step.kind) {
            Kind.DO_BLOCK -> FirstBlock(onDataChanged, onBack, onNext)

            Kind.PERMS -> {
                val usageOk = remember(probe) { hasUsageAccess(ctx) }
                val overlayOk = remember(probe) { canOverlay(ctx) }
                val notifOk = remember(probe) { notificationsAllowed(ctx) }
                PermRow(1, "Accès à l'usage", "savoir quelle app est ouverte", usageOk) {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
                Spacer(Modifier.height(10.dp))
                PermRow(2, "Superposition", "afficher le verrou par-dessus", overlayOk) {
                    ctx.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:${ctx.packageName}")
                        )
                    )
                }
                Spacer(Modifier.height(10.dp))
                PermRow(3, "Notifications", "te rappeler tes blocs à l'heure", notifOk) {
                    openAppNotificationSettings(ctx)
                }
                Spacer(Modifier.height(18.dp))
                NavRow(onBack, if (usageOk && overlayOk && notifOk) "Continuer" else "Plus tard", onNext)
            }

            Kind.HOME -> {
                val homeOk = remember(probe) { isDefaultHome(ctx) }
                BwButton(
                    if (homeOk) "LifeOS est ton écran d'accueil ✓" else "Définir LifeOS par défaut",
                    ghost = homeOk
                ) { openHomeSettings(ctx) }
                if (!homeOk) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Dans la liste qui s'ouvre : choisis LifeOS, puis « Toujours ».",
                        color = Bw.G4, fontSize = 12.sp, lineHeight = 18.sp
                    )
                }
                Spacer(Modifier.height(18.dp))
                NavRow(onBack, if (homeOk) "Continuer" else "Plus tard", onNext)
            }

            Kind.FINAL -> {
                BwButton("Ouvrir mon plan") { onOpenPlan() }
                Spacer(Modifier.height(10.dp))
                BwButton("Entrer dans LifeOS", ghost = true) { onFinish() }
                Spacer(Modifier.height(10.dp))
                BwButton("Retour", ghost = true) { onBack() }
            }

            Kind.CARD -> NavRow(onBack, "Suivant", onNext)

            else -> { // INTRO
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BwButton("Passer", Modifier.weight(1f), ghost = true) { onSkip() }
                    BwButton("Commencer", Modifier.weight(1f)) { onNext() }
                }
            }
        }
    }
}

/**
 * Le pas où l'utilisateur agit : il crée de VRAIS blocs dans son planning du jour.
 * Le bouton « Suivant » reste bloqué tant qu'il n'y en a aucun — c'est la seule étape
 * obligatoire de la visite, parce qu'une visite qui finit sur une journée vide ne sert à rien.
 */
@Composable
private fun FirstBlock(onDataChanged: () -> Unit, onBack: () -> Unit, onNext: () -> Unit) {
    val ctxLocal = LocalContext.current
    var name by remember { mutableStateOf("") }
    var time by remember { mutableStateOf("") }
    var nn by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    val today = remember(version) { Schedule.today() }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = time, onValueChange = { time = it },
            label = { Text("HEURE", fontSize = 9.sp, letterSpacing = 2.sp) },
            modifier = Modifier.width(104.dp), colors = bwFieldColors(),
            textStyle = TextStyle(fontSize = 13.sp)
        )
        OutlinedTextField(
            value = name, onValueChange = { name = it },
            label = { Text("CE QUE TU FAIS", fontSize = 9.sp, letterSpacing = 2.sp) },
            modifier = Modifier.weight(1f), colors = bwFieldColors(),
            textStyle = TextStyle(fontSize = 13.sp)
        )
    }
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "NN", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
            color = if (nn) Bw.Black else Bw.G4,
            modifier = Modifier
                .then(if (nn) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                .clickableNoRipple { nn = !nn }
                .padding(horizontal = 14.dp, vertical = 9.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            if (nn) "Non négociable : à faire, point." else "Touche NN si c'est non négociable.",
            color = Bw.G4, fontSize = 11.sp, lineHeight = 16.sp
        )
    }
    Spacer(Modifier.height(12.dp))
    BwButton("Ajouter ce bloc", enabled = name.isNotBlank()) {
        Store.addEvent(Store.dateKey(0), time.trim(), name.trim(), nn, "none")
        runCatching { Notifs.schedule(ctxLocal) }   // le rappel du bloc est armé tout de suite
        name = ""; time = ""; nn = false
        version++
        onDataChanged()
    }

    if (today.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Label("Ta journée — ${today.size} bloc${if (today.size > 1) "s" else ""}")
        Spacer(Modifier.height(6.dp))
        today.forEach { b ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(b.time.ifBlank { "—" }, color = Bw.G4, fontSize = 11.sp, modifier = Modifier.width(74.dp))
                Text(b.name.uppercase(), color = Bw.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (b.nn) Text(
                    "NN", color = Bw.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 3.dp)
                )
            }
        }
    }
    Spacer(Modifier.height(18.dp))
    if (today.isEmpty()) {
        Text(
            "Ajoute au moins un bloc pour continuer.",
            color = Bw.G4, fontSize = 11.sp, letterSpacing = 1.sp
        )
        Spacer(Modifier.height(8.dp))
    }
    NavRow(onBack, "Suivant", onNext, nextEnabled = today.isNotEmpty())
}

/** Une ligne de permission : numéro, ce que c'est, à quoi ça sert, et son état. */
@Composable
private fun PermRow(n: Int, title: String, why: String, ok: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (ok) Bw.White else Bw.G3)
            .clickableNoRipple(onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "$n · ${title.uppercase()}",
                color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp
            )
            Text(why, color = Bw.G4, fontSize = 11.sp)
        }
        Text(
            if (ok) "ACCORDÉ" else "ACTIVER",
            color = if (ok) Bw.White else Bw.Black,
            fontSize = 9.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
            modifier = Modifier
                .then(if (ok) Modifier.border(1.dp, Bw.White) else Modifier.background(Bw.White))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

/* ===== Mini-maquettes : montrer plutôt que décrire ===== */

@Composable
private fun TourArt(art: Art) {
    when (art) {
        Art.BLOCK_NN -> Column(Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(12.dp)) {
            FakeBlock("06h30", "ROUTINE", nn = true, done = true)
            FakeBlock("10h", "RÉVISER LES MATHS", nn = true, done = false)
            FakeBlock("18h", "COURSES", nn = false, done = false)
            Spacer(Modifier.height(8.dp))
            Text(
                "1 NN coché sur 2 → journée pas encore complète.",
                color = Bw.G4, fontSize = 10.sp
            )
        }
        Art.MONTH -> Column(Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                listOf("L", "M", "M", "J", "V", "S", "D").forEach {
                    Text(it, color = Bw.G4, fontSize = 9.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(6.dp))
            repeat(2) { row ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { c ->
                        val day = row * 7 + c + 1
                        val busy = day % 3 == 0
                        val sel = day == 4
                        Column(
                            Modifier.weight(1f).padding(2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                "$day",
                                color = if (sel) Bw.Black else Bw.White, fontSize = 11.sp,
                                fontWeight = if (sel) FontWeight.Black else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .then(if (sel) Modifier.background(Bw.White) else Modifier)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                            if (busy) Text("•", color = Bw.G5, fontSize = 8.sp, lineHeight = 8.sp)
                        }
                    }
                }
            }
        }
        Art.NOTE -> Column(Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(12.dp)) {
            Text("COURSES", color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            listOf("☑ Flocons d'avoine", "☐ Œufs", "☐ Café").forEach {
                Text(it, color = Bw.G5, fontSize = 12.sp, modifier = Modifier.padding(vertical = 1.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text("📎 1 photo · 1 mémo vocal", color = Bw.G4, fontSize = 10.sp)
        }
        Art.LOCK -> Column(
            Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("RÉVISER LES MATHS", color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(4.dp))
            Text("32:14", color = Bw.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(6.dp))
            Text("FUITES : 0", color = Bw.G4, fontSize = 10.sp, letterSpacing = 2.sp)
        }
        Art.HOLD -> Column(
            Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.width(54.dp).height(54.dp).border(2.dp, Bw.White),
                    contentAlignment = Alignment.Center
                ) { Text("◉", color = Bw.White, fontSize = 22.sp) }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("1 SECONDE", color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                    Text("sans relâcher", color = Bw.G4, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("→ le menu de l'élément s'ouvre", color = Bw.G5, fontSize = 11.sp)
        }
        Art.WIDGET -> Column(Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(4) { c ->
                    Box(
                        Modifier.weight(1f).height(34.dp)
                            .border(1.dp, if (c < 2) Bw.White else Bw.G3)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("un widget 2×1 posé sur la grille 4 colonnes", color = Bw.G4, fontSize = 10.sp)
        }
        Art.PENCIL -> Column(Modifier.fillMaxWidth().border(1.dp, Bw.G2).padding(12.dp)) {
            Box(Modifier.fillMaxWidth().height(52.dp).border(1.dp, Bw.G3)) {
                Text(
                    "✎", color = Bw.White, fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .background(Bw.Black)
                        .border(1.dp, Bw.White)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("←", "→", "↑", "↓", "L−", "L+", "H−", "H+").forEach {
                    Text(
                        it, color = Bw.White, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).border(1.dp, Bw.G3).padding(vertical = 6.dp)
                    )
                }
            }
        }
        Art.NONE -> {}
    }
}

@Composable
private fun FakeBlock(time: String, name: String, nn: Boolean, done: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (done) "✕" else "☐", color = Bw.White, fontSize = 11.sp, modifier = Modifier.width(20.dp))
        Text(time, color = Bw.G4, fontSize = 10.sp, modifier = Modifier.width(46.dp))
        Text(
            name, color = if (done) Bw.G4 else Bw.White, fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
        )
        if (nn) Text(
            "NN", color = Bw.White, fontSize = 7.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 3.dp)
        )
    }
}

@Composable
private fun NavRow(onBack: () -> Unit, nextLabel: String, onNext: () -> Unit, nextEnabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BwButton("Retour", Modifier.weight(1f), ghost = true) { onBack() }
        BwButton(nextLabel, Modifier.weight(1f), enabled = nextEnabled) { onNext() }
    }
}

/** Barre d'avancement + compteur : 16 pastilles seraient illisibles. */
@Composable
private fun Progress(index: Int) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(Bw.G2)) {
            Box(
                Modifier
                    .fillMaxWidth((index + 1f) / steps.size)
                    .height(2.dp)
                    .background(Bw.White)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "${index + 1} / ${steps.size}",
            color = Bw.G4, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp
        )
    }
}

/** Clic sans effet visuel material (l'overlay gère son propre style). */
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.pointerInput(onClick) { detectTapGestures { onClick() } }
