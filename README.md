# kmp-network

A Kotlin Multiplatform library for calling JSON APIs from Android and iOS. Built on Ktor.

- Typed results: failures are returned, not thrown
- Retries with growing delays, and a time limit for each try
- Fixed and changing headers, for all calls or for a group of APIs
- Access token handling: one refresh at a time, while other calls wait for the new token

If your backend has the `/auth/v1` API that [kmp-auth](https://github.com/kamy-labs/kmp-auth) uses, add that library
instead. It includes this one and takes care of login and tokens.

## Requirements

| | |
|---|---|
| Android | 8.0 (`minSdk 26`) or later |
| iOS | `iosArm64`, `iosSimulatorArm64` (no Intel simulator) |
| Kotlin | 2.5.0 |
| Android Gradle Plugin | 9.3.1 |

Desktop and web are not supported. The library doesn't depend on Compose.

It is compiled as part of your app's build, so keep your Kotlin and Android Gradle Plugin versions in line with these.

## Add it to your app

There is no Maven release yet, so add the source as a Git submodule:

```shell
git submodule add git@github.com:kamy-labs/kmp-network.git modules/kmp-network
```

`settings.gradle.kts`:

```kotlin
includeBuild("modules/kmp-network")
```

`build.gradle.kts` of your shared module:

```kotlin
plugins {
    // For your own @Serializable classes. Use the same version as Kotlin.
    kotlin("plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.tk.network:network")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
        }
    }
}
```

The library already declares the Android internet permission.

## Quick start

Create one `ApiClient` per backend and keep it for the life of the app.

```kotlin
@Serializable
data class User(val id: Int, val name: String)

val api = ApiClient(
    networkConfig {
        baseUrl = "https://api.example.com"
    },
)

suspend fun loadUser(): String =
    when (val result = api.get<User>("/users/1")) {
        is ApiResult.Success -> result.data.name
        is ApiResult.Failure -> when (val error = result.error) {
            is ApiError.Http -> "Server error ${error.status} ${error.code}"
            is ApiError.Network -> "No connection"
            is ApiError.Serialization -> "Unexpected response"
            ApiError.SessionExpired -> "Please sign in"
            ApiError.SessionChanging -> "Please try again"
        }
    }
```

## Making calls

```kotlin
@Serializable
data class NewUser(val name: String)

suspend fun examples() {
    api.get<List<User>>("/users", query = mapOf("page" to 1, "search" to null)) // null values are left out
    api.post<User, NewUser>("/users", NewUser("Asha"))
    api.put<User, NewUser>("/users/1", NewUser("Asha"))
    api.delete<Unit>("/users/1") // Unit ignores the response body
}
```

In a request body, fields that are null or equal to their default value are not sent. In a response, unknown fields
are ignored.

## Errors

| `ApiError` | Meaning |
|---|---|
| `Http` | The server answered with a status other than 2xx |
| `Network` | No response: offline, timeout or failed connection |
| `Serialization` | The request or response body doesn't fit the Kotlin type |
| `SessionExpired` | The user is signed out, or the session is over |
| `SessionChanging` | A logout or account deletion is running |

`Http.code` and `Http.message` are filled in when the server uses this format. Otherwise they are null.

```json
{ "error": { "code": "USER_NOT_FOUND", "message": "No such user" } }
```

## Settings

All settings except `baseUrl` are optional.

| In `networkConfig { }` | Default | |
|---|---|---|
| `baseUrl` | | Required |
| `defaultHeaders` | none | Fixed headers for every call |
| `headerProviders` | none | Headers whose values can change |
| `retryPolicy` | 2 retries | See [Retries](#retries) |
| `retryRules` | none | Retry policies for some groups |
| `requestTimeoutMs` | `15_000` | Time limit for each try |
| `enableLogging` | `false` | See [Network log](#network-log) |
| `tokenStore`, `tokenRefresher` | none | See [Access tokens](#access-tokens) |
| `authErrorRules` | every 401 | Which errors mean the token or session has expired |
| `onSessionExpired` | nothing | Called when the server ends the session |

### Headers

```kotlin
var language = "en"

val config = networkConfig {
    baseUrl = "https://api.example.com"
    defaultHeaders = mapOf("X-Platform" to "android")
    headerProviders += ScopedHeaderProvider { mapOf("Accept-Language" to language) }
}
```

A header provider is asked before every try, so it always sends the current value.

### Groups

A group holds the settings shared by a set of APIs. It uses the same connections as the client it comes from.

```kotlin
val payments = api.group("payments") {
    basePath = "/payments/v1"
    headers = mapOf("X-Channel" to "app")
    retry = RetryPolicy.NONE
}
```

To apply a header provider or retry rule to some groups only, use `Scope.Only(setOf("payments"))` or
`Scope.AllExcept(setOf("payments"))`.

### Retries

By default a call is tried up to three times after a connection error, a timeout, a 5xx response or a 429 response.

**This includes `POST`.** Turn retries off for calls that must not run twice, such as payments:

```kotlin
suspend fun pay(order: NewUser) =
    api.post<Unit, NewUser>("/pay", order, CallOptions(retry = RetryPolicy.NONE))
```

`CallOptions` can also change the timeout, headers and token use of a single call. It wins over the group, and the
group wins over `networkConfig`.

## Network log

Set `enableLogging = true` to print every call: its URL, method, status and headers.

| Running on | Where to look | Filter |
|---|---|---|
| iPhone, started from Xcode | The Xcode console (⇧⌘C) | `HttpClient` |
| Android | Logcat | `tag:System.out` |

Request and response bodies are never printed. Header values that could be private, such as keys and tokens, are hidden.
URLs are printed in full, so don't put private values in them.

Turn it on in debug builds only. `commonMain`:

```kotlin
fun createApi(isDebug: Boolean) = ApiClient(
    networkConfig {
        baseUrl = "https://api.example.com"
        enableLogging = isDebug
    },
)
```

`androidMain`:

```kotlin
fun isDebugBuild(context: Context): Boolean =
    context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
```

`iosMain`:

```kotlin
@OptIn(ExperimentalNativeApi::class)
fun isDebugBuild(): Boolean = Platform.isDebugBinary
```

## Access tokens

Set these two together to send `Authorization: Bearer <token>`:

- `TokenStore`: where the tokens are kept
- `TokenRefresher`: how to get new ones from your backend

```kotlin
@Serializable
class RefreshRequest(val refreshToken: String)

@Serializable
class RefreshResponse(val accessToken: String, val refreshToken: String, val expiresIn: Long)

fun createClient(store: TokenStore, showLogin: () -> Unit) = ApiClient(
    networkConfig {
        baseUrl = "https://api.example.com"
        tokenStore = store
        tokenRefresher = TokenRefresher { current, bareClient ->
            // Always use bareClient here. Any other client would wait for this refresh and never return.
            val result = bareClient.post<RefreshResponse, RefreshRequest>(
                "/refresh",
                RefreshRequest(current.refreshToken),
            )
            when (result) {
                is ApiResult.Failure -> result
                is ApiResult.Success -> ApiResult.Success(
                    TokenSnapshot(
                        accessToken = result.data.accessToken,
                        refreshToken = result.data.refreshToken,
                        expiresAtEpochMs = Clock.System.now().toEpochMilliseconds() + result.data.expiresIn * 1_000,
                        generation = current.generation, // a refresh keeps the generation
                    ),
                    result.status,
                )
            }
        }
        onSessionExpired = showLogin // the tokens are already cleared
    },
)
```

A simple store. This one forgets the tokens when the app closes, so a real app should save them in secure storage.

```kotlin
class MemoryTokenStore : TokenStore {
    private val mutex = Mutex()
    private var tokens: TokenSnapshot? = null

    override suspend fun snapshot(): TokenSnapshot? = mutex.withLock { tokens }

    override suspend fun replace(expectedGeneration: Long, tokens: TokenSnapshot?): Boolean = mutex.withLock {
        val isCurrent = this.tokens?.generation == expectedGeneration
        if (isCurrent) this.tokens = tokens
        isCurrent
    }

    /** Call it after a login. Give each login a new, higher generation. */
    suspend fun startSession(tokens: TokenSnapshot) = mutex.withLock { this.tokens = tokens }
}
```

Use `CallOptions(auth = false)`, or `auth = false` in a group, for public APIs such as login. Call
`api.refreshToken()` to get new tokens at once.

### Logout

Mark the calls that must not be lost with `finishBeforeLogout = true`, on the call or its group. Then log out inside
`afterPendingCalls`. It refuses new calls that need a token, waits up to 10 seconds for the marked ones, then runs your block:

```kotlin
suspend fun logout(clearTokens: suspend () -> Unit) = api.afterPendingCalls { client ->
    client.delete<Unit>("/session") // use the client passed to the block
    clearTokens()
}
```

## Run the tests

```shell
./gradlew :network:testAndroidHostTest
```
