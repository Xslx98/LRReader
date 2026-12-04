package com.lanraragi.reader.client.exception

import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Marks a handshake failure on a server certificate the app does not trust.
 * The trust policy that throws it lives in `server`; transport code
 * (`client.api`) only needs to recognise it, so it checks this marker
 * instead of importing the policy's exception type.
 */
interface CertificateTrustFailure

/**
 * Whether [error] or a cause is a [CertificateTrustFailure], or the hostname
 * check's [SSLPeerUnverifiedException] (a certificate issued for another name).
 */
fun isCertificateTrustFailure(error: Throwable): Boolean {
    var t: Throwable? = error
    var depth = 0
    while (t != null && depth < MAX_CAUSE_DEPTH) {
        if (t is CertificateTrustFailure || t is SSLPeerUnverifiedException) return true
        t = t.cause
        depth++
    }
    return false
}

private const val MAX_CAUSE_DEPTH = 8
