// GCM Reader — Ottai driver
// OttaiSetup.kt — read-only cloud steps: sign in, then fetch the keys and formula of the
// sensor already bound to the account by the official Ottai app.
//
// Never binds, unbinds or activates anything. Uses JugglucoNG's ported OttaiCloudClient.

package com.aes.gcm.ottai

import android.content.Context

object OttaiSetup {

    private const val TAG = "OttaiSetup"

    data class Result(val ok: Boolean, val message: String, val sensorId: String? = null)

    fun isSignedIn(ctx: Context): Boolean =
        OttaiRegistry.loadAccessToken(ctx).isNotBlank() && OttaiRegistry.loadGlucoseSecretKey(ctx).isNotBlank()

    fun signedInAs(ctx: Context): String = OttaiRegistry.loadAccountLogin(ctx)

    /** Blocking: call off the main thread. The password is only sent to Ottai and never stored. */
    fun signIn(ctx: Context, email: String, password: String): Result {
        OttaiRegistry.saveApiBase(ctx, OttaiConstants.API_BASE_GLOBAL)
        val r = runCatching { OttaiCloudClient.passwordLogin(ctx, email.trim(), password) }.getOrNull()
        if (r?.ok == true) {
            OttaiRegistry.saveAccountLogin(ctx, email.trim())
            Log.i(TAG, "signed in")
            return Result(true, "Signed in")
        }
        val why = OttaiCloudClient.lastFailure?.text.orEmpty()
        Log.w(TAG, "sign-in failed: $why")
        return Result(false, if (why.isBlank()) "Sign-in failed. Check your email and password." else "Sign-in failed: $why")
    }

    fun signOut(ctx: Context) {
        OttaiCloudClient.clearSession(ctx)
        OttaiRegistry.saveApiBase(ctx, OttaiConstants.API_BASE_GLOBAL)
    }

    /**
     * Blocking. Asks Ottai which sensor this account is using, decrypts its keys and formula
     * and remembers it as the sensor to read. Re-run after starting each new sensor.
     */
    fun findBoundSensor(ctx: Context): Result {
        if (!isSignedIn(ctx)) return Result(false, "Sign in to your Ottai account first.")
        val lookup = runCatching { OttaiCloudClient.getBindDeviceWithResult(ctx) }.getOrNull()
        val failure = lookup?.failure
        if (failure?.isTokenInvalid == true) {
            OttaiCloudClient.clearSession(ctx)
            return Result(false, "Your Ottai session expired. Please sign in again.")
        }
        val device = lookup?.value
        if (device == null || device.mac.isBlank()) {
            Log.w(TAG, "no bound sensor: ${failure?.text}")
            return Result(
                false,
                if (failure == null) "No running sensor on this account. Start the sensor in the Ottai app first."
                else "Couldn't get the sensor from Ottai: ${failure.text}",
            )
        }
        val mac = OttaiConstants.canonicalSensorId(device.mac)
        val materials = OttaiCloudClient.toMaterials(ctx, mac, device)
            ?: return Result(false, "Got the sensor, but couldn't decrypt its keys.")
        if (materials.authKeys == null || materials.method.isBlank()) {
            return Result(false, "The sensor's keys or formula are incomplete (firmware ${materials.deviceVersion}).")
        }
        OttaiRegistry.saveMaterials(ctx, mac, materials)
        OttaiRegistry.saveCurrentSensor(ctx, mac, OttaiConstants.macWithColons(mac))
        Log.i(TAG, "sensor ready firmware=${materials.deviceVersion} activeTime=${materials.activeTimeMs > 0}")
        return Result(true, "Found your sensor (firmware ${materials.deviceVersion}).", mac)
    }
}
