package com.example.njuportal

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.io.File

object Prefs {

    private const val PREFS_NAME = "nju_portal_secure_prefs"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "password"

    // Backup restore can bring back encrypted prefs without the old key material.
    // Recreate the file instead of crashing when that happens on a new device.
    private fun getSecurePrefs(context: Context): SharedPreferences {
        return try {
            createSecurePrefs(context)
        } catch (_: Exception) {
            clearCorruptedSecurePrefs(context)
            createSecurePrefs(context)
        }
    }

    private fun createSecurePrefs(context: Context): SharedPreferences {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)

        return EncryptedSharedPreferences.create(
                PREFS_NAME,
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun clearCorruptedSecurePrefs(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.deleteSharedPreferences(PREFS_NAME)
            return
        }

        val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        File(sharedPrefsDir, "$PREFS_NAME.xml").delete()
    }

    fun saveCredentials(context: Context, username: String, password: String) {
        val sp = getSecurePrefs(context)
        sp.edit().putString(KEY_USERNAME, username).putString(KEY_PASSWORD, password).apply()
    }

    fun loadCredentials(context: Context): Pair<String?, String?> {
        val sp = getSecurePrefs(context)
        val u = sp.getString(KEY_USERNAME, null)
        val p = sp.getString(KEY_PASSWORD, null)
        return u to p
    }

    fun clearCredentials(context: Context) {
        val sp = getSecurePrefs(context)
        sp.edit().clear().apply()
    }
}
