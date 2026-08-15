package fr.bellenguez.lifeos

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * FLASH — le petit mot qui dit « c'est fait ».
 *
 * Épingler une app, retirer un événement, cocher un calendrier : la plupart de ces gestes
 * ne renvoyaient AUCUN signal. L'écran ne bougeait pas toujours de façon évidente, et on
 * finissait par retoucher le bouton en croyant avoir raté son coup.
 *
 * Ce n'est volontairement pas un `Toast` Android : le système impose sa pilule grise
 * arrondie, étrangère au noir et blanc de LifeOS, et elle survit à l'app. Ici c'est un
 * simple bandeau rendu par-dessus l'écran, qui s'efface tout seul.
 *
 * Usage : `Flash.show("Épinglé à l'accueil")` depuis n'importe où, y compris hors composable.
 */
object Flash {

    /** Message courant, null quand rien n'est affiché. */
    val message = mutableStateOf<String?>(null)

    /** Incrémenté à chaque envoi : re-déclenche le compte à rebours même à texte identique
     *  (deux « Épinglé à l'accueil » d'affilée doivent chacun rallumer le bandeau). */
    val seq = mutableIntStateOf(0)

    fun show(text: String) {
        message.value = text
        seq.intValue++
    }
}

/** À poser une seule fois, en dernier, à la racine de l'écran : il se dessine au-dessus. */
@Composable
fun FlashHost() {
    val text = Flash.message.value
    val seq = Flash.seq.intValue

    LaunchedEffect(seq) {
        if (Flash.message.value != null) {
            delay(1800)
            Flash.message.value = null
        }
    }

    // fondu : apparition franche, disparition douce — on ne veut pas que ça clignote
    val visible = text != null
    val a by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 90 else 280),
        label = "flash"
    )
    if (a <= 0.01f) return

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
        Text(
            (text ?: "").uppercase(),
            color = Bw.Black,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 28.dp, vertical = 96.dp)
                .alpha(a)
                // inversé (fond blanc, texte noir) : impossible à confondre avec le contenu,
                // qui est toujours blanc sur noir
                .background(Bw.White)
                .border(1.dp, Bw.White)
                .padding(horizontal = 18.dp, vertical = 11.dp)
        )
    }
}
