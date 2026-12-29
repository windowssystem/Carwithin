/*
 * Protocol facts re-implemented from App/TailingIdentity.swift (GPL-3.0, same repository).
 * No upstream AGPL source copied.
 */
package com.example.carwithin

import android.content.Context
import android.os.Build
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID

/**
 * Persistent RSA-2048 identity for PXC/EasyConn. The dashboard verifies the phone by
 * checking the signature over its HUID using the reported SPKI public key.
 *
 * Signature algorithm is NONEwithRSA (PKCS#1 v1.5, no digest) over raw HUID UTF-8 bytes,
 * matching iOS SecKeyCreateSignature(..., .rsaSignatureDigestPKCS1v15Raw, ...).
 */
internal class PxcIdentity private constructor(
    val keyPair: KeyPair,
    val phoneId: String,
) {
    /** X.509 SubjectPublicKeyInfo DER, base64 for the 0x10011 clientInfo "pubkey" field. */
    fun publicKeySpkiBase64(): String =
        Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)

    /** PKCS#1 v1.5 raw RSA signature over HUID UTF-8 bytes, base64 for "encryptedHUID". */
    fun signHuid(huid: String): String {
        val msg = huid.toByteArray(Charsets.UTF_8)
        require(msg.isNotEmpty()) { "HUID must not be empty" }
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(keyPair.private)
        sig.update(msg)
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    /** Self-check: verify the signature with the public key. */
    fun verifyHuid(huid: String, signatureBase64: String): Boolean {
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initVerify(keyPair.public)
        sig.update(huid.toByteArray(Charsets.UTF_8))
        return sig.verify(Base64.decode(signatureBase64, Base64.NO_WRAP))
    }

    companion object {
        private const val PREFS = "pxc_identity_v1"
        private const val K_PRIVATE = "private_pkcs8"
        private const val K_PUBLIC = "public_spki"
        private const val K_PHONE_ID = "phone_uuid"

        @Volatile private var cached: PxcIdentity? = null

        fun get(context: Context): PxcIdentity {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val loaded = loadOrCreate(context.applicationContext)
                cached = loaded
                return loaded
            }
        }

        private fun loadOrCreate(context: Context): PxcIdentity {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val privB64 = prefs.getString(K_PRIVATE, null)
            val pubB64 = prefs.getString(K_PUBLIC, null)
            val phoneId = prefs.getString(K_PHONE_ID, null)
            if (privB64 != null && pubB64 != null && !phoneId.isNullOrBlank()) {
                try {
                    val kf = KeyFactory.getInstance("RSA")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP)))
                    val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP)))
                    return PxcIdentity(KeyPair(pub, priv), phoneId)
                } catch (_: Exception) {
                    // Corrupt storage: regenerate below.
                }
            }
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048)
            val pair = gen.generateKeyPair()
            val id = UUID.randomUUID().toString()
            val ok = prefs.edit()
                .putString(K_PRIVATE, Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
                .putString(K_PUBLIC, Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
                .putString(K_PHONE_ID, id)
                .commit()
            if (!ok) throw IllegalStateException("无法保存 PXC 身份")
            return PxcIdentity(pair, id)
        }

        fun deviceModel(): String = Build.MODEL ?: "Android"
        fun deviceBrand(): String = Build.BRAND ?: "Android"
        fun osVersion(): String = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString()
    }
}
