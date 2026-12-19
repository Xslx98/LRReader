package com.lanraragi.reader

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.server.SecureCredentialStore
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest

/**
 * This client with name resolution replaced, so that a public host name
 * reaches a local MockWebServer: [onlyHost] (every host when null) resolves
 * to [address]; other names resolve as usual.
 */
fun OkHttpClient.resolving(onlyHost: String? = null, address: String): OkHttpClient = newBuilder()
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            if (onlyHost == null || hostname == onlyHost) {
                listOf(InetAddress.getByName(address))
            } else {
                Dns.SYSTEM.lookup(hostname)
            }
    })
    .build()

/** Signing data whose one signer is [certificate] (any text stands for a certificate). */
fun signingInfoOf(certificate: String): SigningInfo =
    Shadow.newInstanceOf(SigningInfo::class.java).also {
        shadowOf(it).setSignatures(arrayOf(Signature(certificate.toByteArray())))
    }

/** The package manager reports the installed app as signed by [certificate]. */
fun Context.installedAppSignedBy(certificate: String) {
    shadowOf(packageManager).getInternalMutablePackageInfo(packageName).signingInfo = signingInfoOf(certificate)
}

/** The package manager reads [apk] as an update of this app signed by [certificate]. */
fun Context.apkSignedBy(apk: File, certificate: String) {
    val app = packageName
    shadowOf(packageManager).setPackageArchiveInfo(
        apk.path,
        PackageInfo().apply {
            packageName = app
            signingInfo = signingInfoOf(certificate)
        },
    )
}

/** Lower-case hex SHA-256 of [bytes], as a release asset's digest is written. */
fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Removes what ServerTrust persisted (pins, imported CAs), which outlives a test in the sandbox's prefs. */
fun wipeStoredServerTrust(context: Context) {
    context.getSharedPreferences("server_trust", Context.MODE_PRIVATE).edit().clear().commit()
}

/**
 * Runs [block] with a pattern app lock set, on a secure store of its own,
 * and removes both afterwards.
 */
internal inline fun <T> withAppLock(context: Context, block: () -> T): T {
    SecureCredentialStore.initializeForTesting(
        context.getSharedPreferences("with_app_lock_test", Context.MODE_PRIVATE)
    )
    try {
        AppLockCredentials.setPattern("0123")
        return block()
    } finally {
        SecureCredentialStore.clear()
    }
}
