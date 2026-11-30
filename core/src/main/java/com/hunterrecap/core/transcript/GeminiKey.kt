package com.hunterrecap.core.transcript

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val AI_STUDIO = "https://aistudio.google.com/apikey"
const val MISSING_KEY = "Settings ထဲမှာ Gemini API key ထည့်ပါ — AI Studio မှာ အခမဲ့ လုပ်လို့ရပါတယ်"
internal const val INVALID_KEY = "API key မှားနေပါတယ် — key ကို ပြန်စစ်ပါ"
internal const val RATE_LIMIT = "limit ပြည့်နေပါတယ် — ခဏစောင့်ပြီး ပြန်လုပ်ပါ"

object GeminiKey {
    @Suppress("DEPRECATION")
    private fun preferences(context: Context) = EncryptedSharedPreferences.create(
        context.applicationContext, "gemini-private",
        MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    suspend fun save(context: Context, value: String) = withContext(Dispatchers.IO) {
        check(preferences(context).edit().putString("credential", value.trim()).commit())
    }

    fun hasKey(context: Context): Boolean =
        preferences(context).getString("credential", null)?.isNotBlank() == true

    suspend fun delete(context: Context) = withContext(Dispatchers.IO) {
        check(preferences(context).edit().remove("credential").commit())
    }

    internal fun read(context: Context): String = preferences(context).getString("credential", null)
        ?.takeIf { it.isNotBlank() } ?: throw TranscriptError(MISSING_KEY)
}

internal class TranscriptError(message: String) : Exception(message)
