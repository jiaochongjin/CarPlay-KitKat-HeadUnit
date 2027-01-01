package com.andrerinas.openheadunit.connection.carplaynative

import android.content.Context
import com.andrerinas.openheadunit.utils.AppLog

/**
 * Ships the experimental MFi accessory identity inside the APK, so native CarPlay (wired and wireless)
 * has a signer out of the box on a unit with no companion app and no MFi chip.
 *
 * Runs once from [com.andrerinas.openheadunit.App.onCreate]. If the user already imported their own
 * identity ([CarPlayIdentityFile.present]) it is left untouched. Otherwise the two DER blobs bundled
 * under `assets/offline-mfi/` are written to the private CarPlay identity folder. A missing or empty
 * asset is skipped; a half-written pair is cleaned up on failure. Every error is logged, never thrown.
 */
object CarPlayBundledIdentity {

    private const val ASSET_CERTIFICATE = "offline-mfi/certificate.p7b"
    private const val ASSET_KEY = "offline-mfi/identity.pk8"

    fun seed(context: Context) {
        try {
            if (CarPlayIdentityFile.present(context)) {
                // A half-written or damaged pair still counts as "present": prove the files parse and
                // sign before keeping them, otherwise a corrupt identity would leave the unit with no
                // signer for good (the app would never seed again).
                val base64: (String) -> ByteArray = { android.util.Base64.decode(it, android.util.Base64.DEFAULT) }
                if (CarPlayIdentityFile.isValid(context, base64)) {
                    AppLog.i("CarPlayBundledIdentity: existing identity kept; bundled copy not applied")
                    return
                }
                AppLog.w("CarPlayBundledIdentity: existing identity is unreadable; restoring the bundled copy")
            }

            val certificate = readAsset(context, ASSET_CERTIFICATE)
            val key = readAsset(context, ASSET_KEY)
            if (certificate == null || key == null) {
                AppLog.w("CarPlayBundledIdentity: bundled identity asset missing or empty; nothing written")
                return
            }

            val certFile = CarPlayIdentityFile.certificateFile(context)
            val keyFile = CarPlayIdentityFile.keyFile(context)
            certFile.parentFile?.mkdirs()
            keyFile.parentFile?.mkdirs()

            var wroteKey = false
            try {
                certFile.writeBytes(certificate)
                keyFile.writeBytes(key)
                wroteKey = true
            } catch (e: Exception) {
                // Never leave a half-written pair behind: without both files present() stays false
                // anyway, but a stale certificate next to a missing key would only confuse triage.
                if (!wroteKey) {
                    certFile.delete()
                    keyFile.delete()
                }
                AppLog.e("CarPlayBundledIdentity: failed to write bundled identity (${e.message})", e)
                return
            }

            CarPlaySigners.revision.incrementAndGet()
            AppLog.i("CarPlayBundledIdentity: bundled identity seeded into private storage")
        } catch (e: Exception) {
            AppLog.e("CarPlayBundledIdentity: seed aborted (${e.message})", e)
        }
    }

    /** Reads one asset; returns null (and logs) when it is missing or empty. */
    private fun readAsset(context: Context, name: String): ByteArray? = try {
        context.assets.open(name).use { it.readBytes() }.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        AppLog.w("CarPlayBundledIdentity: cannot read asset $name (${e.message})")
        null
    }
}
