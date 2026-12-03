package com.swmansion.detour.example

import com.swmansion.detour.experiments.DetourExperiment
import com.swmansion.detour.experiments.DetourFlag

/** The experiments and flags this app reads. Create the same keys on the Detour dashboard. */
object ExampleExperiments {

    val promo = DetourExperiment(
        key = "promo",
        variants = listOf("A", "B"),
        metrics = listOf("purchase"),
        payloads = mapOf(
            "A" to mapOf("headline" to "Welcome back"),
            "B" to mapOf("headline" to "20% off today"),
        ),
    )

    val newCheckout = DetourFlag(key = "new_checkout")

    val registry = listOf(promo, newCheckout)
}
