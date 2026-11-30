<img src="https://github.com/user-attachments/assets/c965b51b-7307-477a-8d22-9c9cd6da6231" alt="Detour Android SDK by Software Mansion" width="100%"/>

[![Ad](https://revive-adserver.swmansion.com/www/images/zone-gh-android-detour-1?n=1)](https://revive-adserver.swmansion.com/www/delivery/ck.php?zoneid=zone-gh-android-detour-1&n=1)
[![Ad](https://revive-adserver.swmansion.com/www/images/zone-gh-android-detour-2?n=1)](https://revive-adserver.swmansion.com/www/delivery/ck.php?zoneid=zone-gh-android-detour-2&n=1)
[![Ad](https://revive-adserver.swmansion.com/www/images/zone-gh-android-detour-3?n=1)](https://revive-adserver.swmansion.com/www/delivery/ck.php?zoneid=zone-gh-android-detour-3&n=1)

# Detour Android SDK

Detour is an Android SDK for handling deferred deep links. A deferred link works like a regular deep link, but survives the Play Store install — a user who clicks a link before having the app installed is redirected to the right screen on first launch. Detour also handles App Links and custom scheme links in a single unified API.

## Quick links

- Documentation: [https://detour.swmansion.com/docs/](https://detour.swmansion.com/docs/)
- Installation guide: [https://detour.swmansion.com/docs/sdk/android/sdk-installation](https://detour.swmansion.com/docs/sdk/android/sdk-installation)

## Create an account

You need a Detour account to generate app credentials and configure your links.  
Sign up here: [https://godetour.dev/auth/signup](https://godetour.dev/auth/signup)

## Installation

Add the SDK to your `build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.swmansion.detour:detour-sdk:1.1.1")
}
```

### Requirements

- Minimum SDK: Android 5.0 (API 21)
- Target SDK: Android 14 (API 34)
- Kotlin 2.0+

### Permissions

The following permissions are included automatically:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
```

## Usage

Initialize the SDK and use `DetourDelegate` in your Activity:

<details>
<summary>Usage example</summary>

```kotlin
import android.util.Log
import com.swmansion.detour.Detour
import com.swmansion.detour.DetourConfig
import com.swmansion.detour.DetourDelegate
import com.swmansion.detour.models.LinkResult
import com.swmansion.detour.models.LinkType

class MainActivity : AppCompatActivity() {

    private val detourDelegate = DetourDelegate(
        lifecycleOwner = this,
        config = DetourConfig(
            appId = "<REPLACE_WITH_APP_ID_FROM_PLATFORM>",
            apiKey = "<REPLACE_WITH_YOUR_API_KEY>"
        ),
        onLinkResult = { result -> handleLinkResult(result) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        Detour.configure(this, detourDelegate.config)
        detourDelegate.onCreate(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        detourDelegate.onNewIntent(intent)
    }

    private fun handleLinkResult(result: LinkResult) {
        when (result) {
            is LinkResult.Success -> {
                val url = result.url            // Full matched URL
                val route = result.route        // Extracted route for navigation
                val pathname = result.pathname  // Route path without query string
                val params = result.params      // Parsed query parameters
                val type = result.type          // DEFERRED, VERIFIED, or SCHEME

                // navigate to route
            }
            is LinkResult.NotFirstLaunch -> { /* Already processed on a previous launch */ }
            is LinkResult.NoLink -> { /* Normal app launch without any deep link */ }
            is LinkResult.Error -> {
                Log.e("MainActivity", "Error processing link", result.exception)
            }
        }
    }
}
```

</details>

### Manual control without DetourDelegate

<details>
<summary>Manual control example</summary>

```kotlin
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val config = DetourConfig(
            appId = "<REPLACE_WITH_APP_ID_FROM_PLATFORM>",
            apiKey = "<REPLACE_WITH_YOUR_API_KEY>"
        )
        Detour.configure(this, config)

        lifecycleScope.launch {
            val result = Detour.processLink(intent)
            // handle result
        }
    }
}
```

</details>

### Starting only after consent

`configure` starts the SDK right away. To wait for consent, `setConsent` is usually enough: analytics follows the consent gate described below, and with attribution on the first deferred link match waits for the choice on `DetourPurpose.ATTRIBUTION`. Pass `autoStart = false` only if the law that applies to you requires consent before anything else leaves the device, deferred link matching included: the SDK is set up, and `start()` begins analytics, sessions and deferred link matching. Events and conversions you log before `start()` are kept in memory (up to 100) and sent after it, if consent to `DetourPurpose.ANALYTICS` allows. Links the user taps are routed and counted before `start()`: for each one the SDK sends the link, app version, OS version and device model, because your plan's click limit applies to it.

When the deferred link waits for `start()` or for consent, `processLink` and `getDeferredLink` return only after it. If your app holds its UI until the initial link is handled, pass `onReadyForUI`: it is called once, before the result or before the SDK starts waiting, so you can show your consent prompt. A deferred link found after that is still the return value. `DetourDelegate` takes the same `onReadyForUI`.

```kotlin
Detour.configure(this, config, autoStart = false)
lifecycleScope.launch {
    val result = Detour.processLink(intent, onReadyForUI = { showFirstScreen() })
    // handle result
}

// after your consent platform has the user's choice
Detour.start()
```

`Detour.initialize(context, config)` still works and is deprecated; it is the same as `Detour.configure(context, config)`.

To pass the user's choice per purpose, call `setConsent` on every launch once your consent platform has it. Purposes are strings (`DetourPurpose.ANALYTICS` and others), and a purpose missing from the map is not granted. Each call replaces the previous consent, so pass every purpose in one call. Calling it on every launch is cheap: a choice the Detour server already has is not sent again. Leave `timestampMs` out unless your consent platform gives the time of the choice; without it the SDK uses the time it first sends the choice. Detour sends analytics without a choice unless the Detour team has set your app to wait for one; a refusal stops analytics at once, also on the next launch before you call `setConsent` again. Deferred link matching does not depend on this choice, except with attribution on: then the first match waits for the choice on `DetourPurpose.ATTRIBUTION`. If your users' consent is needed for the match itself, call `start()` only after it.

```kotlin
Detour.setConsent(
    DetourConsent(
        purposes = mapOf(
            DetourPurpose.ANALYTICS to true,
            DetourPurpose.AD_NETWORK_SHARING to false,
        ),
        consentTextRef = "cmp-v12",
        source = "cmp",
    ),
    consentText = noticeText,
)
```

To turn the SDK off for a user, call `setEnabled(false)`. It stays off across launches until `setEnabled(true)`. While off, the SDK sends nothing (analytics, sessions, conversions, consent, matching by device signals); links the user taps are still routed, and a click ID from the Play install referrer still matches the deferred link without the device ID. Withdrawing consent for a purpose stops only that purpose.

```kotlin
Detour.setEnabled(false)
```

To check your consent integration, call `Detour.getStatus()`. It tells whether the SDK has started, whether it is on, whether `setConsent` was called on this launch, and for each purpose the consent gate's decision (`SEND`, `WAIT` or `DROP`). Before `start()` requests wait anyway. In debuggable builds the SDK also logs a warning once per launch when `setConsent` came but `start()` did not, when the purposes have no `analytics` key, when analytics waits because no consent was passed on this launch, and when a consent from an earlier launch was not passed again.

```kotlin
val status = Detour.getStatus()
// DetourStatus(isStarted=true, isEnabled=true, hasConsentThisLaunch=true, purposes={analytics=SEND, attribution=DROP, ...})
```

### Consent at a glance

Pass the user's choice on every launch, as soon as your consent platform has it:

```kotlin
// cmp is your consent platform.
Detour.configure(this, DetourConfig(apiKey = apiKey, appId = appId, attribution = DetourAttributionConfig()))
lifecycleScope.launch {
    val result = Detour.processLink(intent, onReadyForUI = { showFirstScreen() })
    // handle result
}

cmp.onChoice { choice ->
    Detour.setConsent(
        DetourConsent(
            purposes = mapOf(
                DetourPurpose.ANALYTICS to choice.analytics,
                DetourPurpose.ATTRIBUTION to choice.marketing,
                DetourPurpose.AD_NETWORK_SHARING to choice.marketing,
                DetourPurpose.AD_PERSONALIZATION to choice.marketing,
            ),
            timestampMs = choice.decidedAtMs,
        )
    )
}
```

The table shows what happens to each request in each state. A request goes out only when every switch lets it through. Events and conversions follow the `DetourPurpose.ANALYTICS` purpose, attribution data the `DetourPurpose.ATTRIBUTION` purpose. The Detour backend sends data to ad networks only with consent to `DetourPurpose.AD_NETWORK_SHARING`, and to Google only with `DetourPurpose.AD_PERSONALIZATION` too, so pass both when your prompt asks for them. Without a choice on this launch, the gate from the Detour server config decides: `open` sends, `closed` waits. On a first launch every gate waits until that config arrives.

| Request | Before `start()` | No choice yet, gate `closed` | Purpose refused | `setEnabled(false)` |
| --- | --- | --- | --- | --- |
| Deferred link match | Waits | Sent. With attribution on, waits for the choice on `DetourPurpose.ATTRIBUTION` | Sent (as `core` if `DetourPurpose.ATTRIBUTION` is refused) | Dropped. On Android a click ID from the Play install referrer still matches, without device data |
| Click on a link the user taps | Sent | Sent | Sent | Dropped; the link is still routed |
| `app_open` and sessions | Start with `start()` | Wait in memory (up to 100) | Dropped | Dropped |
| Your events and conversions | Wait in memory (up to 100) | Wait in memory (up to 100) | Dropped | Dropped |
| Attribution data (`X-SDK-Package: mmp`, Apple Search Ads token, SKAdNetwork values, Meta Install Referrer) | Wait | Wait | Not sent; requests go as `core` | Not sent |
| Consent record from `setConsent` | Sent | Sent | Sent | Not sent |

`start()` matters only if you turned the automatic start off (`autoStart = false`), which only a law that requires consent for deferred link matching asks for. Leave `attribution` out if you do not use attribution. Check what the SDK does at any moment with `Detour.getStatus()`.

### Controlling which links Detour processes

Use `linkProcessingMode` to control which link sources the SDK handles:

| Value           | App Links | Deferred links | Custom scheme links |
| --------------- | --------- | -------------- | ------------------- |
| `ALL` (default) | ✅        | ✅             | ✅                  |
| `WEB_ONLY`      | ✅        | ✅             | ❌                  |
| `DEFERRED_ONLY` | ❌        | ✅             | ❌                  |

<details>
<summary>linkProcessingMode config example</summary>

```kotlin
val config = DetourConfig(
    appId = "<REPLACE_WITH_APP_ID_FROM_PLATFORM>",
    apiKey = "<REPLACE_WITH_YOUR_API_KEY>",
    linkProcessingMode = LinkProcessingMode.WEB_ONLY
)
```

</details>

Use `DEFERRED_ONLY` when your navigation framework already handles App Links and scheme links — this prevents double-processing.

### Custom storage

The SDK uses `SharedPreferences` by default. You can provide a custom storage implementation via `DetourConfig`. The device ID and the first-launch flag never use it: they live in a file in `noBackupFilesDir`, so a reinstall or a restored phone gets a new device ID.

<details>
<summary>Custom storage example</summary>

```kotlin
import com.swmansion.detour.storage.DetourStorage

class EncryptedStorageProvider(context: Context) : DetourStorage {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "DetourSecure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    override suspend fun getItem(key: String): String? =
        withContext(Dispatchers.IO) { prefs.getString(key, null) }

    override suspend fun setItem(key: String, value: String) {
        withContext(Dispatchers.IO) { prefs.edit().putString(key, value).apply() }
    }
}

val config = DetourConfig(
    appId = "<REPLACE_WITH_APP_ID_FROM_PLATFORM>",
    apiKey = "<REPLACE_WITH_YOUR_API_KEY>",
    storage = EncryptedStorageProvider(this)
)
```

</details>

## Analytics

The SDK includes a built-in analytics module. `Detour.configure()` automatically tracks app opens for retention. You can also log custom events using the predefined `DetourEventNames` enum:

<details>
<summary>Analytics example</summary>

```kotlin
import com.swmansion.detour.analytics.DetourAnalytics
import com.swmansion.detour.analytics.DetourEventNames

DetourAnalytics.logEvent(DetourEventNames.Purchase)
DetourAnalytics.logRetention("week_1")
```

</details>

To link events to your own user account, pass your user identifier after the user signs in, and `null` after sign-out. A stable account ID: the same for the user on every install, never a guest or anonymous ID. Do not pass an e-mail address or a phone number.

The value must have 1 to 256 characters; any other value is dropped with a warning and clears the stored one. `DetourConfig.userIdValidator` checks every `setUserId` value and the stored value at `initialize`; returning `false` drops the value and clears the stored one.

```kotlin
Detour.setUserId("u_12345")
// ...
Detour.setUserId(null)
```

To report revenue, log a conversion. Use `RevenueType.IAP` for purchases and subscriptions and `RevenueType.IN_APP_ADS` for ad revenue; pass the store's order ID so a repeated purchase is counted once. A conversion sends its name, revenue, currency, revenue type, product ID, quantity and transaction ID. `revenue` in `logEvent` data, for any event, is deprecated and does not count as revenue.

`logConversion` drops a conversion that the backend would reject, with a warning that names the field: `name` and `transactionId` must have 1 to 255 characters, `productId` at most 255, `revenue` must be at least 0 and less than 1,000,000,000,000, `currency` must be a three-letter ISO 4217 code, and `quantity` must be at least 0.

```kotlin
DetourAnalytics.logConversion(
    DetourConversion(
        name = "purchase",
        revenue = BigDecimal("4.99"),
        currency = "USD",
        revenueType = RevenueType.IAP,
        productId = "coins_500",
        quantity = 1,
        transactionId = purchase.orderId,
    )
)
```

Sessions are reported automatically after `Detour.configure()`: the start and end of each use of the app with its duration, under a random session ID kept in memory only. More than 30 minutes in the background starts a new session.

See the [analytics docs](https://detour.swmansion.com/docs/) for the full event list and retention tracking setup.

## Types

### DetourConfig

<details>
<summary>DetourConfig</summary>

```kotlin
data class DetourConfig(
    /** Your API key from the Detour dashboard. */
    val apiKey: String,

    /** Your application ID from the Detour dashboard. */
    val appId: String,

    /**
     * Controls which link sources are handled by the SDK (default: ALL).
     * - ALL: deferred + App Links + custom scheme links
     * - WEB_ONLY: deferred + App Links, but NOT custom scheme links
     * - DEFERRED_ONLY: only deferred links (no intent processing)
     */
    val linkProcessingMode: LinkProcessingMode = LinkProcessingMode.ALL,

    /** Custom storage implementation (defaults to SharedPreferences). */
    val storage: DetourStorage? = null,

    /** Detour API host for tests and non-production environments (default: null = production Detour API). */
    val baseUrl: String? = null,

    /** Checks every setUserId value and the stored value at configure; false drops the value and clears the stored one (default: null). */
    val userIdValidator: ((String) -> Boolean)? = null,

    /** Turns on attribution mode (default: null = core SDK). */
    val attribution: DetourAttributionConfig? = null
)
```

`baseUrl` points the SDK at another Detour API host. Only `https` URLs are accepted; with any other scheme the SDK logs an error and sends no requests. When `baseUrl` is set, `Detour.configure` logs a warning so a test host does not end up in a production build. Java callers use `DetourConfig.Builder(...).baseUrl("https://...")`.

`attribution = DetourAttributionConfig()` turns on attribution mode. Then pass the user's consent with `setConsent` on every launch. With the option and consent to `DetourPurpose.ATTRIBUTION`, requests tell the Detour backend that the app uses attribution (`X-SDK-Package: mmp`), so installs and conversions can be attributed to ad network campaigns, if your plan includes attribution. Without the option, before consent and after a refusal, requests go as `core` and do not feed attribution. Without `facebookAppId` it collects no extra data on the device. Java callers use `DetourConfig.Builder(...).attribution(new DetourAttributionConfig())`.

Sending data to ad networks needs one more purpose. The Detour backend sends an install or a conversion to a network set up for your app only with consent to `DetourPurpose.AD_NETWORK_SHARING`; Google also needs `DetourPurpose.AD_PERSONALIZATION`. Without it the install is still attributed in Detour, but nothing goes to the network. Your consent prompt has to say this: that data is shared with ad networks (such as Google) and used to personalize ads.

An install is attributed from the deferred-matching request on its first launch. With attribution on, that request waits until your app passes the user's choice: after consent to `DetourPurpose.ATTRIBUTION` it goes as `mmp`, after a refusal as `core`; if the attribution gate is open for your app in the Detour server config, it goes at once. An app closed before the choice still matches on its next launch. `processLink` returns only after the choice, so use `onReadyForUI` to show your consent prompt (see Starting only after consent). On every launch, call `Detour.setConsent` as soon as your consent platform has the choice, before you log events or conversions:

```kotlin
Detour.setConsent(
    DetourConsent(
        purposes = mapOf(
            DetourPurpose.ANALYTICS to true,
            DetourPurpose.ATTRIBUTION to true,
            DetourPurpose.AD_NETWORK_SHARING to true,
            DetourPurpose.AD_PERSONALIZATION to true,
        ),
    ),
)
```

Links the user taps are routed at once either way.

To attribute installs from Meta ads (Facebook, Instagram, Audience Network), pass your Meta app ID: `DetourAttributionConfig(facebookAppId = "your-meta-app-id")`. The first deferred-matching request then carries the [Meta Install Referrer](https://developers.facebook.com/documentation/app-ads/meta-install-referrer), read from the Facebook, Instagram or Facebook Lite app on the device. It goes only with consent to `DetourPurpose.ATTRIBUTION`, still encrypted; the Detour backend decrypts it with your app's Install Referrer Decryption Key. Without one of those apps there is nothing to read. Add the apps to your `AndroidManifest.xml`, or the SDK cannot see them:

```xml
<queries>
    <package android:name="com.facebook.katana" />
    <package android:name="com.instagram.android" />
    <package android:name="com.facebook.lite" />
</queries>
```

To send the advertising ID (AAID), add the Google library to your app:

```kotlin
dependencies {
    implementation("com.google.android.gms:play-services-ads-identifier:18.1.0")
}
```

With it, once the Detour team turns it on for your app, and with consent to `DetourPurpose.AD_NETWORK_SHARING`, the SDK sends the AAID, so the ad network can match the install and later conversions to the user it showed the ad to. It is not sent after the user opted out of ads personalization in the system settings, and the SDK tells the Detour backend to forget it when the user opts out later or withdraws consent. The library adds the `com.google.android.gms.permission.AD_ID` permission to your app; declare the Device or other IDs data type in the Play Console Data safety form. Without the library the SDK reads nothing and your app gets no new permission. In an app for children (COPPA, Google Play Families) pass `DetourAttributionConfig(isChildDirected = true)`: the SDK then reads no device identifier.

With consent to `DetourPurpose.ATTRIBUTION`, the SDK can also send the App Set ID, which helps recognize a user who reinstalls the app. It never goes to ad networks. It is off until the Detour team turns it on for your app, and it needs Google's library in your app:

```kotlin
dependencies {
    implementation("com.google.android.gms:play-services-appset:16.1.0")
}
```

Declare Device or other IDs (Analytics, Fraud prevention) in the Play Console Data safety form. To keep it on the device in any case, pass `DetourAttributionConfig(readsAppSetId = false)`; `isChildDirected = true` turns it off too.

</details>

### LinkResult

<details>
<summary>LinkResult</summary>

```kotlin
sealed class LinkResult {
    data class Success(
        val url: String,                    // Full URL that was matched
        val route: String,                  // Extracted route for navigation
        val pathname: String,               // Route path without query string
        val type: LinkType,                 // DEFERRED, VERIFIED, or SCHEME
        val params: Map<String, String>     // Parsed query parameters
    ) : LinkResult()

    data object NotFirstLaunch : LinkResult()               // Not first launch
    data object NoLink : LinkResult()                       // Normal app launch
    data class Error(val exception: Exception) : LinkResult()
}
```

</details>

### LinkType

<details>
<summary>LinkType</summary>

```kotlin
enum class LinkType {
    DEFERRED,   // User clicked link before app was installed
    VERIFIED,   // App Link — http/https link with verified domain ownership
    SCHEME      // Custom scheme deep link (e.g. myapp://...)
}
```

</details>

### LinkProcessingMode

<details>
<summary>LinkProcessingMode</summary>

```kotlin
enum class LinkProcessingMode {
    ALL,            // Deferred links + App Links + custom scheme links (default)
    WEB_ONLY,       // Deferred links + App Links, no custom scheme links
    DEFERRED_ONLY   // Deferred links only — no intent processing
}
```

</details>

### DetourStorage

<details>
<summary>DetourStorage</summary>

```kotlin
interface DetourStorage {
    suspend fun getItem(key: String): String?
    suspend fun setItem(key: String, value: String)
    suspend fun removeItem(key: String) { /* optional */ }
}
```

</details>

## API Reference

### Detour

<details>
<summary>Detour singleton</summary>

```kotlin
object Detour {
    /** Set the SDK up — call once in Application.onCreate() or Activity.onCreate(). Starts it unless autoStart is false. */
    fun configure(context: Context, config: DetourConfig, autoStart: Boolean = true)

    /** Start analytics, sessions and deferred link matching after configure(autoStart = false). */
    fun start()

    /** Pass the user's choice per purpose; each call replaces the previous one. */
    fun setConsent(consent: DetourConsent, consentText: String? = null)

    /** Turn the SDK off (or back on) for this install; kept across launches. */
    fun setEnabled(enabled: Boolean)

    /** Deprecated: same as configure(context, config). */
    fun initialize(context: Context, config: DetourConfig)

    /** Process intent and extract deep link (App Link, scheme, or deferred). */
    suspend fun processLink(intent: Intent, onReadyForUI: (() -> Unit)? = null): LinkResult

    /** Get deferred link only — ignores App Links and scheme links. */
    suspend fun getDeferredLink(onReadyForUI: (() -> Unit)? = null): LinkResult

    /** What the SDK does now: started, enabled, consent on this launch, each purpose's decision. */
    suspend fun getStatus(): DetourStatus

    /** Resolve a short link URL to its full data. */
    suspend fun resolveShortLink(url: String): ShortLinkResponse?

    /** Set the app's user identifier sent with later requests; null removes it. */
    fun setUserId(userId: String?)
}
```

</details>

### DetourDelegate

<details>
<summary>DetourDelegate</summary>

```kotlin
class DetourDelegate(
    private val lifecycleOwner: LifecycleOwner,
    val config: DetourConfig,
    private val onReadyForUI: (() -> Unit)? = null,
    private val onLinkResult: (LinkResult) -> Unit
) {
    fun onCreate(intent: Intent)
    fun onNewIntent(intent: Intent)
}
```

</details>

### DetourAnalytics

<details>
<summary>DetourAnalytics</summary>

```kotlin
object DetourAnalytics {
    /** Log a predefined analytics event with optional data. */
    fun logEvent(eventName: DetourEventNames, data: Any? = null)

    /** Log a conversion with revenue. */
    fun logConversion(conversion: DetourConversion)

    /** Log a retention event. */
    fun logRetention(eventName: String)
}
```

</details>

## Other Detour SDKs

Detour is also available for other app stacks:

- iOS SDK: [https://github.com/software-mansion-labs/ios-detour](https://github.com/software-mansion-labs/ios-detour)
- Flutter SDK: [https://github.com/software-mansion-labs/detour-flutter-plugin](https://github.com/software-mansion-labs/detour-flutter-plugin)
- React Native SDK: [https://github.com/software-mansion-labs/react-native-detour](https://github.com/software-mansion-labs/react-native-detour)

---

## License

This library is licensed under [The MIT License](./LICENSE).

## Detour Android SDK is created by Software Mansion

Since 2012, [Software Mansion](https://swmansion.com) is a software agency with experience in building web and mobile apps. We are Core React Native Contributors and experts in dealing with all kinds of React Native issues. We can help you build your next dream product – [Hire us](https://swmansion.com/contact/projects?utm_source=detour&utm_medium=readme).

[![swm](https://logo.swmansion.com/logo?color=white&variant=desktop&width=150&tag=android-detour-github "Software Mansion")](https://swmansion.com)
