package com.tk.network

/**
 * Supplies headers whose values can change, such as the language.
 * Called before every try. If it throws, the call fails with [ApiError.Network].
 */
public fun interface HeaderProvider {
    public suspend fun headers(): Map<String, String>
}