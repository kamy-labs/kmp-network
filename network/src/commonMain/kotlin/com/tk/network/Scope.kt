package com.tk.network

/** Which API groups a header provider or retry rule applies to. Calls without a group belong to `"default"`. */
public sealed interface Scope {
    public data object All : Scope
    public data class AllExcept(val groups: Set<String>) : Scope
    public data class Only(val groups: Set<String>) : Scope
}

internal fun Scope.includes(group: String): Boolean = when (this) {
    Scope.All -> true
    is Scope.AllExcept -> group !in groups
    is Scope.Only -> group in groups
}

public data class ScopedHeaderProvider(
    val scope: Scope = Scope.All,
    val provider: HeaderProvider,
)

public data class ScopedRetryPolicy(
    val scope: Scope,
    val policy: RetryPolicy,
)