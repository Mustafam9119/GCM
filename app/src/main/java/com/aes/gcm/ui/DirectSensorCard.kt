package com.aes.gcm.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aes.gcm.ottai.OttaiRegistry
import com.aes.gcm.ottai.OttaiSetup
import com.aes.gcm.service.SensorService
import com.aes.gcm.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sign in to Ottai, find the running sensor, and start/stop reading it over Bluetooth. */
@Composable
fun DirectSensorCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var signedIn by remember { mutableStateOf(OttaiSetup.isSignedIn(ctx)) }
    var sensorId by remember { mutableStateOf(OttaiRegistry.loadCurrentSensorId(ctx)) }
    var running by remember { mutableStateOf(SensorService.isEnabled(ctx)) }
    var email by remember { mutableStateOf(OttaiSetup.signedInAs(ctx)) }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val serviceStatus by SensorService.status.collectAsStateWithLifecycle()

    val permissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT) else add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val btOk = result[Manifest.permission.BLUETOOTH_CONNECT] ?: result[Manifest.permission.ACCESS_FINE_LOCATION] ?: true
        if (btOk || hasBluetoothPermission(ctx)) {
            SensorService.start(ctx)
            running = true
        } else {
            message = "GCM Reader needs the Nearby devices permission to talk to the sensor."
        }
    }

    WhiteCard {
        Text("Read the sensor directly", fontSize = 17.sp, fontWeight = FontWeight.Medium)
        Text(
            "GCM Reader connects to your Ottai sensor itself. Start each new sensor in the Ottai app first, " +
                "then close the Ottai app, because only one app can be connected to the sensor at a time.",
            color = Color(0xFF444A52), fontSize = 14.sp, lineHeight = 20.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
        )

        if (!signedIn) {
            OutlinedTextField(
                value = email, onValueChange = { email = it }, singleLine = true,
                label = { Text("Ottai account email") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password, onValueChange = { password = it }, singleLine = true,
                label = { Text("Password") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            Button(
                enabled = !busy && email.isNotBlank() && password.isNotBlank(),
                onClick = {
                    busy = true
                    message = "Signing in…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { OttaiSetup.signIn(ctx, email, password) }
                        password = ""
                        signedIn = r.ok
                        message = r.message
                        if (r.ok) {
                            message = "Signed in. Looking for your sensor…"
                            val f = withContext(Dispatchers.IO) { OttaiSetup.findBoundSensor(ctx) }
                            message = f.message
                            if (f.ok) sensorId = f.sensorId
                        }
                        busy = false
                    }
                },
                modifier = Modifier.padding(top = 10.dp),
            ) { Text("Sign in") }
            Text(
                "Your password goes only to Ottai and isn't saved. Signing in here may sign the Ottai app out.",
                color = GcmColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
            )
        } else {
            Text(
                "Ottai account: ${OttaiSetup.signedInAs(ctx).ifBlank { "signed in" }}" +
                    (sensorId?.let { "\nSensor: ${it.takeLast(4)} (last 4)" } ?: "\nNo sensor found yet"),
                fontSize = 14.sp, color = Color(0xFF444A52),
            )
            if (running) {
                Text("Status: $serviceStatus", fontSize = 14.sp, color = GcmColors.Blue, modifier = Modifier.padding(top = 6.dp))
            }
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (sensorId != null && !running) {
                    Button(onClick = {
                        if (hasBluetoothPermission(ctx)) {
                            SensorService.start(ctx); running = true
                        } else {
                            launcher.launch(permissions)
                        }
                    }) { Text("Start reading") }
                } else if (running) {
                    Button(onClick = { SensorService.stop(ctx); running = false }) { Text("Stop reading") }
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        message = "Looking for your sensor…"
                        scope.launch {
                            val f = withContext(Dispatchers.IO) { OttaiSetup.findBoundSensor(ctx) }
                            message = f.message
                            if (f.ok) {
                                val changed = f.sensorId != sensorId
                                sensorId = f.sensorId
                                if (changed && running) { SensorService.stop(ctx); SensorService.start(ctx) }
                            }
                            if (!OttaiSetup.isSignedIn(ctx)) signedIn = false
                            busy = false
                        }
                    },
                ) { Text("Find my sensor") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { shareLog(ctx) }) { Text("Share log") }
                TextButton(onClick = {
                    SensorService.stop(ctx); running = false
                    OttaiSetup.signOut(ctx); signedIn = false; message = "Signed out"
                }) { Text("Sign out") }
            }
        }
        message?.let { Text(it, fontSize = 13.sp, color = GcmColors.TextMuted, modifier = Modifier.padding(top = 6.dp)) }
    }
}

private fun hasBluetoothPermission(ctx: Context): Boolean {
    val p = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.ACCESS_FINE_LOCATION
    return ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
}

/** Shares the app's log (no passwords, tokens or keys are ever written to it). */
private fun shareLog(ctx: Context) {
    val file = AppLog.logFile()?.takeIf { it.exists() } ?: return
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Share GCM Reader log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
