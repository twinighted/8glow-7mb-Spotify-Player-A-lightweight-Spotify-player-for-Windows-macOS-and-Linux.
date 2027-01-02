package io.github.twinighted.rustifymobile.core

/**
 * Receives refreshed Spotify tokens from the native playback engine and writes
 * them straight into the Keystore-encrypted TokenStore, so a refresh token
 * rotated while the app is in the background is never lost.
 */
object TokenBridge {
    @Volatile
    private var store: TokenStore? = null

    fun init(tokenStore: TokenStore) {
        store = tokenStore
    }

    @JvmStatic
    fun persist(access: String, refresh: String, expiresAtMs: Long, seq: Long) {
        if (store == null) return
        if (access.isEmpty() && refresh.isEmpty()) return
        val ok = runCatching { Repo.persistRotatedTokens(access, refresh, expiresAtMs, seq) }.isSuccess
        SpyLogger.event("TOKEN", "rotation_persisted ok=$ok seq=$seq expiresAtMs=$expiresAtMs")
    }

    /** Token refresh completion from the native engine; never receives token values. */
    @JvmStatic
    fun refreshResult(startedWallMs: Long, durationMs: Long, ok: Boolean) {
        SpyLogger.tokenRefreshResult(startedWallMs, durationMs, ok)
    }
}
