package com.swmansion.detour.experiments

internal object Bucketing {

    fun bucket(deviceId: String, key: String): Int = (MurmurHash3.hash("$deviceId:$key") % 100).toInt()

    fun enrollmentBucket(deviceId: String, key: String): Int =
        (MurmurHash3.hash("$deviceId:$key:enroll") % 100).toInt()

    // Keep in sync with the dashboard's `variantsByBucket`. Both repos test `bucket-vectors.json`.
    fun bucketToMultiVariant(bucket: Int, variants: List<String>, weights: Map<String, Double>): String {
        if (variants.isEmpty()) return "A"

        fun weightOf(variant: String) = maxOf(0.0, weights[variant] ?: 0.0)
        val totalWeight = variants.sumOf { weightOf(it) }
        if (totalWeight > 0) {
            val position = (bucket / 100.0) * totalWeight
            var cumulative = 0.0
            for (variant in variants) {
                cumulative += weightOf(variant)
                if (position < cumulative) return variant
            }
            return variants.last()
        }

        val index = bucket * variants.size / 100
        return variants[minOf(index, variants.size - 1)]
    }
}
