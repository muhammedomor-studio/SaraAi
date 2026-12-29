package com.example.actions

/**
 * Safety guardrails ported from Orion:
 * - Blocks banking, mobile wallet, crypto, authenticator, and password apps from AI automation.
 * - Redacts OTPs / 4-8 digit codes before sending screen text or notifications to any LLM.
 * - Rejects USSD dial strings and prevents saving passwords/PINs into local memory.
 */
object OrionSafety {

    private val blockedPackages = setOf(
        "com.bkash.customerapp",
        "com.konasl.nagad",
        "com.dbbl.nexus.pay",
        "com.dbbl.rocket",
        "com.upay.customer",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.paypal.android.p2pmobile",
        "com.binance.dev",
        "com.coinbase.android",
        "com.bitwarden.mobile",
        "com.x8bit.bitwarden",
        "com.lastpass.lpandroid",
        "com.agilebits.onepassword"
    )

    private val blockedWords = Regex(
        "(?<![\\p{L}\\p{M}])(bank|banking|bkash|nagad|rocket|upay|cellfin|surecash|tap|wallet|pay|paypal|binance|authenticator|password|বিকাশ|নগদ|রকেট|ব্যাংক)(?![\\p{L}\\p{M}])",
        RegexOption.IGNORE_CASE
    )

    private val blockedSubstring = Regex(
        "bank|bkash|nagad|rocket|upay|cellfin|wallet|paypal|binance|authenticator|password|ব্যাংক",
        RegexOption.IGNORE_CASE
    )

    private val riskyTapRegex = Regex(
        "send|pay|transfer|confirm|buy|order|delete|remove|uninstall|reset|logout|sign out|পাঠান|পেমেন্ট|নিশ্চিত|ডিলিট|মুছুন",
        RegexOption.IGNORE_CASE
    )

    private val secretMemoryRegex = Regex(
        "\\b\\d{4,}\\b|password|passwd|pin code|\\bpin\\b|otp|cvv|পাসওয়ার্ড|পাসওয়ার্ড|পিন|ওটিপি",
        RegexOption.IGNORE_CASE
    )

    private val otpMaskRegex = Regex("\\b\\d{4,8}\\b")

    fun isBlockedApp(label: String, packageName: String = ""): Boolean {
        val pkgLower = packageName.lowercase()
        if (pkgLower in blockedPackages) return true
        if (blockedWords.containsMatchIn(label)) return true
        return blockedSubstring.containsMatchIn("$label $pkgLower")
    }

    fun isRiskyButton(label: String): Boolean = riskyTapRegex.containsMatchIn(label)

    fun containsSecretForMemory(fact: String): Boolean = secretMemoryRegex.containsMatchIn(fact)

    fun redactSensitiveCodes(text: String): String = otpMaskRegex.replace(text, "****")

    fun isDialableNumber(number: String): Boolean {
        val trimmed = number.trim()
        return trimmed.matches(Regex("\\+?[0-9 ()-]{3,}")) &&
            !trimmed.contains('*') && !trimmed.contains('#')
    }
}
