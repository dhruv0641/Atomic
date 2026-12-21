package com.friday.assistant.core.safety

/**
 * Code-enforced screen automation policy.
 *
 * Screen control operates strictly on a user-editable allowlist.
 * Google Pay, UPI/banking, payment, authenticator, and password manager apps
 * are unconditionally blocked and can never be added to the allowlist.
 */
object ScreenControlPolicy {

    val hardBlockedExactPackages: Set<String> = setOf(
        // Google Pay & Wallet
        "com.google.android.apps.nbu.paisa.user",
        "com.google.android.apps.walletnfcrel",
        // Major UPI & Indian Payment Apps
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.dreamplug.androidapp", // CRED
        "in.amazon.mShop.android.shopping", // Amazon Pay surface
        "com.whatsapp.w4b", // guard if needed? keep exact payment/bank/auth below
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        // Authenticators & 2FA
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.duosecurity.duomobile",
        "org.fedorahosted.freeotp",
        "com.beemdevelopment.aegis",
        "com.yubico.yubioath",
        // Password Managers
        "com.x8bit.bitwarden",
        "com.bitwarden.authenticator",
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "keepass2android.keepass2android",
        "com.kunzisoft.keepass.free",
        "com.dashlane",
        "com.lastpass.lpandroid",
        "proton.android.pass",
        "com.nordpass.android.app.password.manager",
        // System Settings / Lock / Package Installer / Permission Controller
        "com.android.settings",
        "com.android.systemui",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.managedprovisioning",
        "com.oplus.safecenter",
        "com.coloros.safecenter",
        "com.oplus.settings"
    ).minus("com.whatsapp.w4b").minus("in.amazon.mShop.android.shopping")

    val hardBlockedKeywords: Set<String> = setOf(
        "bank",
        "upi",
        "paisa",
        "paytm",
        "phonepe",
        "bhim",
        "wallet",
        "authenticator",
        "totp",
        "otp",
        "password",
        "keepass",
        "bitwarden",
        "1password",
        "onepassword",
        "dashlane",
        "lastpass",
        "protonpass",
        "nordpass",
        "keyguard",
        "credential",
        "permissioncontroller"
    )

    fun isHardBlocked(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return true
        val normalized = packageName.trim().lowercase()
        if (normalized in hardBlockedExactPackages) return true
        return hardBlockedKeywords.any { keyword -> normalized.contains(keyword) }
    }

    fun isAutomationPermitted(packageName: String?, userAllowlist: Set<String>): Boolean {
        if (packageName.isNullOrBlank()) return false
        val normalized = packageName.trim().lowercase()
        if (isHardBlocked(normalized)) return false
        return userAllowlist.any { it.trim().lowercase() == normalized }
    }

    fun sanitizeAllowlist(candidatePackages: Set<String>): Set<String> =
        candidatePackages
            .map { it.trim() }
            .filter { it.isNotBlank() && !isHardBlocked(it) }
            .toSortedSet()

    fun addToAllowlist(current: Set<String>, packageName: String): Result<Set<String>> {
        val trimmed = packageName.trim()
        if (trimmed.isBlank()) {
            return Result.failure(IllegalArgumentException("Package name cannot be blank"))
        }
        if (isHardBlocked(trimmed)) {
            return Result.failure(
                SecurityException("App '$trimmed' is permanently blocked by Friday safety policy")
            )
        }
        return Result.success(sanitizeAllowlist(current + trimmed))
    }
}
