package com.swmansion.detour.experiments

// A copy of the server's rule for App Event names, as this module posts outcomes itself and the
// Detour SDK it builds on has no such check. Keep in sync with the server.

private val APP_EVENT_NAME_PATTERN = Regex("^[a-z0-9_]{1,64}$")

// `af_` marks events imported from AppsFlyer; `dt_` is kept for Detour's own names.
private val RESERVED_EVENT_NAME_PREFIXES = listOf("af_", "dt_")

// The server turns these into link clicks, so an app may not log them itself.
private val RESERVED_EVENT_NAMES = setOf("opened_via_universal_link")

// Why the server would refuse `name`, or `null` when it is a valid event name.
internal fun eventNameProblem(name: String): String? = when {
    !APP_EVENT_NAME_PATTERN.matches(name) -> "event names must match ${APP_EVENT_NAME_PATTERN.pattern}"
    RESERVED_EVENT_NAME_PREFIXES.any { name.startsWith(it) } ->
        "the ${RESERVED_EVENT_NAME_PREFIXES.joinToString(" and ")} prefixes are reserved"
    name in RESERVED_EVENT_NAMES -> "this name is reserved for Detour"
    else -> null
}
