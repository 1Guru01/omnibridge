package app.omnibridge.android

// Count Unicode code points, as the Windows app does, rather than UTF-16 code units.
internal fun displayName(input: String): String? {
    if (input.any { it.isISOControl() }) return null
    return input.trim().takeIf { it.codePointCount(0, it.length) in 1..32 }
}
