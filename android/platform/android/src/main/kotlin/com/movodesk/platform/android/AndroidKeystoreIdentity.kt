package com.movodesk.platform.android

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.movodesk.domain.CryptoTranscripts
import com.movodesk.protocol.EcdsaSignatureFormat
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/**
 * Generates and stores a non-exportable ECDSA P-256 identity keypair inside Android Keystore
 * (preferring StrongBox when available, with automatic fallback to TEE).
 * Passes RAW canonical transcript bytes into SHA256withECDSA (no double-hashing).
 */
class AndroidKeystoreIdentity(context: Context) {
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString(KEY_DEVICE_ID, null) ?: "and-${UUID.randomUUID()}".also {
        prefs.edit().putString(KEY_DEVICE_ID, it).apply()
    }

    val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    init {
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            generateKeyPair()
        }
    }

    fun publicKeySpkiBytes(): ByteArray =
        keyStore.getCertificate(KEY_ALIAS).publicKey.encoded

    fun publicKeySpkiBase64Url(): String =
        CryptoTranscripts.toBase64Url(publicKeySpkiBytes())

    /**
     * Signs raw length-prefixed canonical transcript bytes with SHA256withECDSA and converts
     * Android's ASN.1 DER output to 64-byte IEEE P1363 (r || s) wire format.
     */
    fun signTranscriptP1363(rawTranscript: ByteArray): ByteArray {
        val privateKey = keyStore.getKey(KEY_ALIAS, null) as PrivateKey
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(rawTranscript)
        }
        val derBytes = sig.sign()
        return EcdsaSignatureFormat.derToP1363(derBytes)
    }

    private fun generateKeyPair() {
        try {
            generateInternal(useStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        } catch (_: StrongBoxUnavailableException) {
            generateInternal(useStrongBox = false)
        }
    }

    private fun generateInternal(useStrongBox: Boolean) {
        val specBuilder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)

        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            specBuilder.setIsStrongBoxBacked(true)
        }

        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        kpg.initialize(specBuilder.build())
        kpg.generateKeyPair()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "movodesk_device_identity_p256"
        const val PREFS_NAME = "movodesk_identity"
        const val KEY_DEVICE_ID = "device_id"
    }
}
