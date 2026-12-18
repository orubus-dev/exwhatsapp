package app.orubus.exwa.ui.screens

import app.orubus.exwa.Accounts

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Process
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.R
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.CrashNet
import kotlin.concurrent.thread

/**
 * exwa recovery — the plain, unshakeable screen shown when two launches in
 * a row died before the main thread answered (the all-versions ANR loop).
 *
 * ZERO engines run here: no glass, no DataStore flows, no theme machinery,
 * no network, no service start. Whatever wedged the normal launch cannot
 * touch this screen. It offers exactly two moves:
 *   - Copy report — the on-device diagnostic log (crash stacks, watchdog
 *     main-thread dumps) ready to paste to the developers;
 *   - Reset exwa — wipes every volatile piece of state and ends the
 *     process; the next launch starts completely fresh.
 */
@Composable
fun RecoveryScreen() {
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    val report = remember { CrashNet.report() }

    val ink = Color(0xFF0A0B0D)
    val paper = Color(0xFFFFFFFF)
    val muted = Color(0xFF8A919C)
    val danger = Color(0xFFE5484D)

    Box(
        Modifier
            .fillMaxSize()
            .background(ink)
            .verticalScroll(rememberScrollState())
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp)
                .padding(top = 96.dp, bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.ic_wa_mono),
                contentDescription = "exwa",
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(18.dp))
            Text(
                "exwa recovery mode",
                fontSize = 22.sp,
                fontWeight = FontWeight.Black,
                color = paper
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "exwa hit a wall starting up. This plain screen avoids everything " +
                    "so you can still act. Copy the report and send it to us — " +
                    "or reset for a completely fresh start.",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = muted
            )

            if (report != null) {
                Spacer(Modifier.height(18.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF16181D))
                        .clickable {
                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                            runCatching {
                                cm?.setPrimaryClip(ClipData.newPlainText("exwa report", report))
                                copied = true
                                Toast.makeText(ctx, "Report copied", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .padding(14.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (copied) "Copied — paste it anywhere" else "Tap to copy the report",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = paper
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            report,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            color = muted,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(Modifier.height(26.dp))

            // ---- continue without glass ----------------------------------
            // The escape hatch for a device whose GPU/shader stack went
            // sick: restart into the plain Material look — zero graphics-
            // engine code, zero AGSL, zero backdrop capture. Everything
            // else works exactly the same.
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF5865F2))
                    .clickable(enabled = !resetting) {
                        resetting = true
                        thread {
                            runCatching {
                                kotlinx.coroutines.runBlocking {
                                    ExwaPrefs(ctx).setUiMode("material")
                                }
                            }
                            CrashNet.markAlive()
                            runCatching {
                                Toast.makeText(ctx, "Material look set — reopening exwa", Toast.LENGTH_LONG).show()
                            }
                            Thread.sleep(900)
                            runCatching { Process.killProcess(Process.myPid()) }
                            runCatching { kotlin.system.exitProcess(0) }
                        }
                    }
                    .padding(vertical = 15.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Continue without glass (Material look)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = paper
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "exwa restarts in the flat Material style — no glass engine at " +
                    "all. You can switch back in You → Appearance once the phone " +
                    "is behaving.",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = muted,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(18.dp))

            // ---- reset ----------------------------------------------------
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (resetting) Color(0xFF3A2324) else danger)
                    .clickable(enabled = !resetting) {
                        resetting = true
                        thread {
                            runCatching {
                                CrashNet.resetAll(ctx)
                                // clear the other volatile ledger too
                                ctx.getSharedPreferences(Accounts.scoped("exwa_notify"), Context.MODE_PRIVATE)
                                    .edit().clear().commit()
                            }
                            Thread.sleep(600) // let the toast render
                            runCatching {
                                Toast.makeText(ctx, "Reset done — open exwa again", Toast.LENGTH_LONG).show()
                            }
                            Thread.sleep(900)
                            runCatching { Process.killProcess(Process.myPid()) }
                            runCatching { kotlin.system.exitProcess(0) }
                        }
                    }
                    .padding(vertical = 15.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (resetting) "Resetting…" else "Reset exwa completely",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = paper
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "Reset clears settings and the session on this device — nothing " +
                    "on WhatsApp changes, you simply link again.",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = muted,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(26.dp))
            Text(
                "made by orubus",
                fontSize = 11.sp,
                color = Color(0xFF4A5058)
            )
        }
    }
}
