package com.mts.tikmod.utils

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The TikTok sign-in TikMod may use (only with the user's consent, see Prefs.KEY_LIVE_USE_SESSION) to see the
 * LIVEs of private accounts the user follows, the same way TikTok itself does.
 *
 * - Kept in TikMod's private storage only, encrypted with AES-256-GCM under a key that lives in the Android
 *   Keystore (hardware-backed where the phone has it). The key can't be read out of the phone, not even by
 *   TikMod: only used through the Keystore. A copy of the file is useless anywhere else.
 * - Only ever sent to tiktok.com, over HTTPS, as the Cookie of TikMod's own LIVE requests. Never shown, logged,
 *   exported or backed up (it sits in the no-backup folder).
 * - [clear] deletes the file and the key: nothing can decrypt an old copy afterwards.
 */
object SessionVault {
    private const val ALIAS = "tikmod_session_v1"
    private const val FILE = "session.bin"

    /** Only what a signed-in LIVE request needs. */
    private val KEEP = setOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard", "uid_tt", "uid_tt_ss", "tt-target-idc",
        "tt_csrf_token", "ttwid", "odin_tt", "cmpl_token", "multi_sids", "passport_csrf_token", "store-idc", "store-country-code")

    @Volatile private var cached: String? = null

    fun filter(cookieHeader: String): String? {
        val parts = cookieHeader.split(';').map { it.trim() }.filter { p -> p.substringBefore('=').trim() in KEEP }
        if (parts.none { it.startsWith("sessionid=") || it.startsWith("sid_tt=") }) return null
        return parts.joinToString("; ")
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    @Synchronized
    fun put(ctx: Context, cookie: String): Boolean = runCatching {
        if (cookie == cached) return true
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val enc = c.doFinal(cookie.toByteArray(Charsets.UTF_8))
        val f = File(ctx.noBackupFilesDir, FILE)
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { it.write(c.iv.size); it.write(c.iv); it.write(enc) }
        tmp.renameTo(f)
        cached = cookie
        true
    }.getOrDefault(false)

    /** The sign-in, or null when there is none (or consent is off). */
    @Synchronized
    fun get(ctx: Context): String? {
        if (!com.mts.tikmod.Prefs.bool(ctx, com.mts.tikmod.Prefs.KEY_LIVE_USE_SESSION)) return null
        cached?.let { return it }
        return runCatching {
            val bytes = File(ctx.noBackupFilesDir, FILE).takeIf { it.exists() }?.readBytes() ?: return null
            val ivLen = bytes[0].toInt()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, ivLen))
            String(c.doFinal(bytes, 1 + ivLen, bytes.size - 1 - ivLen), Charsets.UTF_8).also { cached = it }
        }.getOrNull()
    }

    fun has(ctx: Context): Boolean = File(ctx.noBackupFilesDir, FILE).exists()

    /** Forget it for good: the file and the key that could decrypt it. */
    @Synchronized
    fun clear(ctx: Context) {
        cached = null
        runCatching { File(ctx.noBackupFilesDir, FILE).delete() }
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }
}
