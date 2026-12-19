package dev.bubblemap.patcher

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Calendar
import javax.security.auth.x500.X500Principal

/**
 * The key the in-app patcher signs the OPPO Bubble app with. It lives in the Android Keystore (never leaves the
 * phone, nothing to back up or leak). BubbleMap only talks to a com.oplus.ebadge signed with this key, or with
 * BubbleMap's own key (builds made with patch/patch.ps1 on a PC).
 */
object PatchKey {
    private const val ALIAS = "bubblemap_patch_signer"
    const val TARGET = "com.oplus.ebadge"

    fun get(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val start = Calendar.getInstance()
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .setCertificateSubject(X500Principal("CN=BubbleMap patch, O=BubbleMap"))
                        .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                        .setCertificateNotBefore(start.time)
                        .setCertificateNotAfter(end.time)
                        .build()
                )
                generateKeyPair()
            }
        }
        return (ks.getKey(ALIAS, null) as PrivateKey) to (ks.getCertificate(ALIAS) as X509Certificate)
    }

    private fun existingCertSha256(): String? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getCertificate(ALIAS) as? X509Certificate)?.let { sha256(it.encoded) }
    }.getOrNull()

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun signerDigests(ctx: Context, pkg: String): Set<String> = runCatching {
        val info = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val si = info.signingInfo ?: return emptySet()
        val sigs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        sigs.map { sha256(it.toByteArray()) }.toSet()
    }.getOrDefault(emptySet())

    /** Digests a com.oplus.ebadge may be signed with to be trusted by BubbleMap. */
    fun trustedDigests(ctx: Context): Set<String> =
        signerDigests(ctx, ctx.packageName) + listOfNotNull(existingCertSha256())

    /** True if the installed OPPO app was signed by this phone's patch key (so a new patch can update it in place). */
    fun installedWithPatchKey(ctx: Context): Boolean {
        val mine = existingCertSha256() ?: return false
        return mine in signerDigests(ctx, TARGET)
    }

    /** Is this calling package a com.oplus.ebadge we patched (or a PC build signed with BubbleMap's key)? */
    fun isTrustedCaller(ctx: Context, pkg: String): Boolean =
        pkg == TARGET && signerDigests(ctx, pkg).any { it in trustedDigests(ctx) }

    enum class TargetState { NOT_INSTALLED, ORIGINAL, PATCHED }

    fun targetState(ctx: Context): TargetState {
        val digests = signerDigests(ctx, TARGET)
        if (digests.isEmpty()) {
            val installed = runCatching { ctx.packageManager.getPackageInfo(TARGET, 0) }.isSuccess
            return if (installed) TargetState.ORIGINAL else TargetState.NOT_INSTALLED
        }
        return if (digests.any { it in trustedDigests(ctx) }) TargetState.PATCHED else TargetState.ORIGINAL
    }
}
