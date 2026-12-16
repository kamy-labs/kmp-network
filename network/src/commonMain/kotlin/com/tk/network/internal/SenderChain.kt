package com.tk.network.internal

import com.tk.network.ApiClient
import com.tk.network.NetworkConfig
import io.ktor.client.HttpClient
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The first link of the chain, and the parts that [ApiClient] talks to directly. Those need a token store. */
internal class SenderChain(
    val sender: Sender,
    val tokens: TokenRefreshCoordinator? = null,
    val pendingCalls: PendingCallsSender? = null,
)

/** Puts the chain together: pending calls, then retry, then token, then send. */
internal fun createSenderChain(config: NetworkConfig, httpClient: HttpClient): SenderChain {
    val http = HttpSender(config, httpClient)
    val store = config.tokenStore
    val refresher = config.tokenRefresher
    if (store == null || refresher == null) return SenderChain(RetrySender(http, config))

    val bareClient = ApiClient(SenderChain(http)) // straight to the last link: no token, no retries
    val tokens = TokenRefreshCoordinator(
        store = store,
        rules = config.authErrorRules,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        now = { Clock.System.now().toEpochMilliseconds() },
        onSessionExpired = config.onSessionExpired,
        refresh = { refresher.refresh(it, bareClient) },
    )
    val pendingCalls = PendingCallsSender(
        awaitRunningRefresh = tokens::awaitRunningRefresh,
        next = RetrySender(AuthSender(http, tokens, config.authErrorRules), config),
    )
    return SenderChain(pendingCalls, tokens, pendingCalls)
}
