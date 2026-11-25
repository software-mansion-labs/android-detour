package com.swmansion.detour.example

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.swmansion.detour.example.databinding.ActivityMainBinding
import com.swmansion.detour.example.storage.EncryptedStorageProvider
import com.swmansion.detour.Detour
import com.swmansion.detour.DetourConfig
import com.swmansion.detour.DetourDelegate
import com.swmansion.detour.analytics.DetourAnalytics
import com.swmansion.detour.analytics.DetourEventNames
import com.swmansion.detour.models.LinkProcessingMode
import com.swmansion.detour.models.LinkResult
import com.swmansion.detour.models.LinkType
import com.swmansion.detour.example.BuildConfig
import com.swmansion.detour.experiments.DetourExperiments
import com.swmansion.detour.experiments.DetourExperimentsConfig
import kotlinx.coroutines.launch

/**
 * Full example: DetourDelegate + LinkProcessingMode.ALL.
 *
 * Handles Universal Links (https), custom scheme links (swmansion://),
 * and deferred links automatically. This is the recommended setup for most apps.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val detourDelegate by lazy {
        DetourDelegate(
            lifecycleOwner = this,
            config = DetourConfig(
                apiKey = BuildConfig.DETOUR_API_KEY,
                appId = BuildConfig.DETOUR_APP_ID,
                // LinkProcessingMode controls which link sources the SDK handles:
                //   ALL           – Universal Links + custom schemes + deferred (default)
                //   WEB_ONLY      – Universal Links + deferred, ignores custom schemes
                //   DEFERRED_ONLY – only deferred links; use when your nav framework
                //                   (e.g. Jetpack Navigation) already handles intents
                linkProcessingMode = LinkProcessingMode.ALL,
                storage = EncryptedStorageProvider(this)
            ),
            onLinkResult = { result -> handleLinkResult(result) }
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        Detour.initialize(this, detourDelegate.config)
        startExperiments()
        setupButtons()

        // Process links (Universal + Scheme + Deferred)
        detourDelegate.onCreate(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Debuggable builds: `?detour_experiments_force=promo:B` forces a variant.
        if (DetourExperiments.handleIntent(intent)) renderExperiments()
        detourDelegate.onNewIntent(intent)
    }

    private fun handleLinkResult(result: LinkResult) {
        when (result) {
            is LinkResult.Success -> {
                binding.statusText.text = buildString {
                    append("Link processed!\n\n")
                    append("Type: ${result.type}\n")
                    append("Link: ${result.url}\n")
                    append("Route: ${result.route}\n")
                    append("Pathname: ${result.pathname}\n")
                    if (result.params.isNotEmpty()) {
                        append("Query params:\n")
                        result.params.forEach { (key, value) -> append("$key: $value\n") }
                    }
                }

                Log.d(TAG, "Link: ${result.url}")
                Log.d(TAG, "Route: ${result.route}")
                Log.d(TAG, "Pathname: ${result.pathname}")
                Log.d(TAG, "Params: ${result.params}")
                Log.d(TAG, "Type: ${result.type}")

                // --- Analytics: log a ReEngage event for every link-driven app open ---
                // Pass the link type as "source" so you can segment by channel in the Dashboard.
                DetourAnalytics.logEvent(
                    DetourEventNames.ReEngage,
                    mapOf("source" to result.type.name.lowercase(), "route" to result.route)
                )

                when (result.type) {
                    LinkType.DEFERRED -> Log.d(TAG, "Deferred link click detected")
                    LinkType.VERIFIED -> Log.d(TAG, "Verified link click detected")
                    LinkType.SCHEME -> Log.d(TAG, "Scheme link click detected")
                }

                navigateToRoute(result.route, result.params)
            }

            is LinkResult.NotFirstLaunch -> {
                binding.statusText.text =
                    "Not first launch\n\nDeferred links only work on first app install."
                Log.d(TAG, "Not first launch")
            }

            is LinkResult.NoLink -> {
                binding.statusText.text = "No deep link detected"
                Log.d(TAG, "Normal app launch")
            }

            is LinkResult.Error -> {
                binding.statusText.text = "Error: ${result.exception.message}"
                Log.e(TAG, "Error processing link", result.exception)
                Toast.makeText(this, "Error processing link", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun navigateToRoute(route: String, params: Map<String, String> = emptyMap()) {
        when {
            route.startsWith("/products/") -> {
                val productId = route.removePrefix("/products/").split("?").first().trim('/')
                if (productId.isNotEmpty()) {
                    startActivity(Intent(this, ProductActivity::class.java).apply {
                        putExtra("productId", productId)
                        putExtra("params", HashMap(params))
                    })
                }
            }

            route.startsWith("/promo") -> {
                startActivity(Intent(this, PromoActivity::class.java))
            }

            else -> {
                Toast.makeText(this, "Unknown route: $route", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startExperiments() {
        // The same API key, App ID and storage as Detour, so both SDKs share the device id.
        DetourExperiments.start(
            this,
            DetourExperimentsConfig(
                apiKey = BuildConfig.DETOUR_API_KEY,
                appId = BuildConfig.DETOUR_APP_ID,
                registry = ExampleExperiments.registry,
                storage = detourDelegate.config.storage,
            )
        )
        DetourExperiments.handleIntent(intent)

        // Reads before the session starts return the defaults; render again once it has.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DetourExperiments.isReady.collect { renderExperiments() }
            }
        }
    }

    private fun renderExperiments() {
        val promo = DetourExperiments.experiment(ExampleExperiments.promo)
        val checkout = DetourExperiments.flag(ExampleExperiments.newCheckout)
        binding.experimentsText.text = buildString {
            append("promo: ${promo.variant} (${promo.source.wireName})\n")
            append("headline: ${promo.payload?.get("headline") ?: "-"}\n")
            append("new_checkout: ${if (checkout.isEnabled) "on" else "off"} (${checkout.source.wireName})\n")
            append(if (promo.isResolved) "Session started" else "Waiting for the session...")
        }
        Log.d(TAG, "Experiments: $promo, $checkout")
    }

    private fun setupButtons() {
        binding.btnProduct.setOnClickListener {
            startActivity(Intent(this, ProductActivity::class.java))
        }

        binding.btnPromo.setOnClickListener {
            startActivity(Intent(this, PromoActivity::class.java))
        }

        binding.btnLogPurchase.setOnClickListener {
            DetourExperiments.experiment(ExampleExperiments.promo).logOutcome("purchase", value = 9.99)
            Toast.makeText(this, "Outcome logged", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
