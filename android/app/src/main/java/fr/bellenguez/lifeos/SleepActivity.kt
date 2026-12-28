package fr.bellenguez.lifeos

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Écran de verrouillage nocturne / Sommeil ("CLOSE THE DAY").
 * Actif dès la clôture de la journée jusqu'au lendemain matin 05:00.
 * Bloque les applications distrayantes et coupe le partage de connexion.
 * Autorise les applications de base indispensables (horloge, paramètres,
 * ankidroid, banxo, revolut, caméra, elsa speak, keep notes, téléphone, messages, whatsapp).
 * Déverrouillage automatique garanti à 05:00.
 */
class SleepActivity : ComponentActivity() {

    private val finishReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)

        val filter = IntentFilter(SleepManager.ACTION_FINISH_SLEEP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(finishReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(finishReceiver, filter)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Pas de sortie par retour
            }
        })

        setContent {
            SleepScreen()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!Store.isDayClosed()) {
            finish()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(finishReceiver)
        } catch (_: Exception) {}
        super.onDestroy()
    }
}

private data class AllowedApp(
    val name: String,
    val launch: (Context) -> Unit
)

@Composable
private fun SleepScreen() {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = Date()
            if (!Store.isDayClosed()) {
                (ctx as? ComponentActivity)?.finish()
                break
            }
        }
    }

    val timeStr = SimpleDateFormat("HH:mm", Locale.FRANCE).format(now)
    val dateStr = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).uppercase()

    val apps = remember {
        listOf(
            AllowedApp("HORLOGE") { launchClock(it) },
            AllowedApp("PARAMÈTRES") { launchSettings(it) },
            AllowedApp("ANKIDROID") { launchAnki(it) },
            AllowedApp("ELSA SPEAK") { launchElsa(it) },
            AllowedApp("BANXO") { launchBanxo(it) },
            AllowedApp("REVOLUT") { launchRevolut(it) },
            AllowedApp("TÉLÉPHONE") { launchPhone(it) },
            AllowedApp("MESSAGES") { launchMessages(it) },
            AllowedApp("WHATSAPP") { launchWhatsApp(it) },
            AllowedApp("KEEP NOTES") { launchKeepNotes(it) },
            AllowedApp("CAMÉRA") { launchCamera(it) }
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Bw.Black)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))

        Text(
            timeStr,
            color = Bw.White,
            fontSize = 64.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 2.sp
        )
        Text(
            dateStr,
            color = Bw.G4,
            fontSize = 11.sp,
            letterSpacing = 3.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(24.dp))

        Text(
            "JOURNÉE FERMÉE · SOMMEIL",
            color = Bw.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 3.sp
        )

        Spacer(Modifier.height(8.dp))

        Text(
            "Déverrouillage automatique à 05:00",
            color = Bw.G5,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp
        )

        Spacer(Modifier.height(24.dp))

        Text(
            "APPLICATIONS AUTORISÉES",
            color = Bw.G4,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Start
        )

        Spacer(Modifier.height(12.dp))

        // Grille des apps autorisées 2 par 2
        for (i in apps.indices step 2) {
            val app1 = apps[i]
            val app2 = apps.getOrNull(i + 1)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AppButton(
                    modifier = Modifier.weight(1f),
                    name = app1.name,
                    onClick = { app1.launch(ctx) }
                )
                if (app2 != null) {
                    AppButton(
                        modifier = Modifier.weight(1f),
                        name = app2.name,
                        onClick = { app2.launch(ctx) }
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(24.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (n in listOf("112", "15")) {
                Text(
                    "URGENCE $n",
                    color = Bw.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Bw.G1, RoundedCornerShape(50))
                        .border(1.dp, Bw.G3, RoundedCornerShape(50))
                        .clickable { callEmergency(ctx, n) }
                        .padding(horizontal = 18.dp, vertical = 12.dp)
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun AppButton(modifier: Modifier = Modifier, name: String, onClick: () -> Unit) {
    Text(
        name,
        color = Bw.White,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Bw.G1, RoundedCornerShape(16.dp))
            .border(1.dp, Bw.G2, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(vertical = 15.dp, horizontal = 10.dp)
    )
}

private fun launchClock(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.sec.android.app.clockpackage")
        ?: pm.getLaunchIntentForPackage("com.samsung.android.app.clockpack")
        ?: pm.getLaunchIntentForPackage("com.google.android.deskclock")
        ?: pm.getLaunchIntentForPackage("com.android.deskclock")
        ?: Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {}
}

private fun launchSettings(ctx: Context) {
    try {
        val intent = Intent(android.provider.Settings.ACTION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    } catch (_: Exception) {}
}

private fun launchAnki(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.ichi2.anki")
    if (intent != null) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

private fun launchBanxo(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.caisseepargne.android.mobilebanking")
    if (intent != null) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

private fun launchRevolut(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.revolut.revolut")
        ?: pm.getLaunchIntentForPackage("com.revolut.revolutx")
    if (intent != null) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

private fun launchCamera(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.sec.android.app.camera")
        ?: Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {}
}

private fun launchElsa(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("us.nobarriers.elsa")
    if (intent != null) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

private fun launchKeepNotes(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.google.android.keep")
        ?: pm.getLaunchIntentForPackage("com.samsung.android.app.notes")
    if (intent != null) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

private fun launchPhone(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.samsung.android.dialer")
        ?: pm.getLaunchIntentForPackage("com.google.android.dialer")
        ?: Intent(Intent.ACTION_DIAL)
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {}
}

private fun launchMessages(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.google.android.apps.messaging")
        ?: pm.getLaunchIntentForPackage("com.samsung.android.messaging")
        ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {}
}

private fun launchWhatsApp(ctx: Context) {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage("com.whatsapp")
        ?: pm.getLaunchIntentForPackage("com.whatsapp.w4b")
    if (intent != null) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

private fun callEmergency(ctx: Context, number: String) {
    val uri = Uri.parse("tel:$number")
    try {
        ctx.startActivity(Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: SecurityException) {
        ctx.startActivity(Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
