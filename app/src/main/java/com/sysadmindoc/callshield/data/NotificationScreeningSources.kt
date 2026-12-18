package com.sysadmindoc.callshield.data

enum class NotificationScreeningCategory {
    RCS,
    PRIVATE_MESSAGE,
    EMAIL,
}

data class NotificationScreeningSource(
    val packageName: String,
    val stableName: String,
    val category: NotificationScreeningCategory,
    val enabledByDefault: Boolean = false,
)

/** Catalog and privacy gate for notification-layer message screening. */
object NotificationScreeningSources {
    val catalog =
        listOf(
            NotificationScreeningSource(
                "com.google.android.apps.messaging",
                "Google Messages",
                NotificationScreeningCategory.RCS,
                enabledByDefault = true,
            ),
            NotificationScreeningSource(
                "com.samsung.android.messaging",
                "Samsung Messages",
                NotificationScreeningCategory.RCS,
                enabledByDefault = true,
            ),
            NotificationScreeningSource("com.android.mms", "AOSP Messages", NotificationScreeningCategory.RCS),
            NotificationScreeningSource(
                "com.microsoft.android.smsorganizer",
                "SMS Organizer",
                NotificationScreeningCategory.RCS,
            ),
            NotificationScreeningSource(
                "org.thoughtcrime.securesms",
                "Signal",
                NotificationScreeningCategory.PRIVATE_MESSAGE,
            ),
            NotificationScreeningSource("com.whatsapp", "WhatsApp", NotificationScreeningCategory.PRIVATE_MESSAGE),
            NotificationScreeningSource(
                "com.whatsapp.w4b",
                "WhatsApp Business",
                NotificationScreeningCategory.PRIVATE_MESSAGE,
            ),
            NotificationScreeningSource("com.google.android.gm", "Gmail", NotificationScreeningCategory.EMAIL),
            NotificationScreeningSource("com.microsoft.office.outlook", "Outlook", NotificationScreeningCategory.EMAIL),
            NotificationScreeningSource("net.thunderbird.android", "Thunderbird", NotificationScreeningCategory.EMAIL),
        )

    val packageNames: List<String> = catalog.map { it.packageName }

    val defaultEnabledPackages: Set<String> =
        catalog.filterTo(linkedSetOf()) { it.enabledByDefault }.mapTo(linkedSetOf()) { it.packageName }

    private val byPackage = catalog.associateBy { it.packageName }

    fun sourceFor(packageName: String): NotificationScreeningSource? = byPackage[packageName]

    /**
     * The sources on before the user picks any: Google and Samsung Messages,
     * plus the phone's own texting app when it's another one in the catalog
     * (AOSP Messages on Huawei and Xiaomi phones, SMS Organizer). Without it
     * those phones had their texting app off and two apps they don't have on
     * (#63).
     */
    fun defaultPackages(defaultSmsPackage: String?): Set<String> =
        if (defaultSmsPackage != null && sourceFor(defaultSmsPackage)?.category == NotificationScreeningCategory.RCS) {
            defaultEnabledPackages + defaultSmsPackage
        } else {
            defaultEnabledPackages
        }

    fun enabledPackages(
        storedPackages: Set<String>?,
        defaultSmsPackage: String? = null,
    ): Set<String> = supportedOnly(storedPackages ?: defaultPackages(defaultSmsPackage))

    private fun supportedOnly(packages: Set<String>): Set<String> = packages.filterTo(linkedSetOf()) { it in byPackage }

    /** Must be checked before notification extras are read. */
    fun shouldReadPackage(
        packageName: String,
        enabledPackages: Set<String>,
    ): Boolean = sourceFor(packageName) != null && packageName in enabledPackages
}
