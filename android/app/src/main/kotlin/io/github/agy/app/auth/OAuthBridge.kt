package io.github.agy.app.auth

/**
 * One-shot rendezvous between OAuthLoginActivity and whoever started the login
 * (RuntimeBridge's `authenticate` handler).
 */
object OAuthBridge {

    @Volatile
    private var pending: ((String?, String?) -> Unit)? = null

    fun expect(callback: (String?, String?) -> Unit) {
        pending = callback
    }

    fun cancelPending() {
        pending = null
    }

    fun deliver(code: String?, error: String?) {
        val cb = pending
        pending = null
        cb?.invoke(code, error)
    }
}
