-keepattributes *Annotation*

# Room entities and DAOs
-keep class com.sysadmindoc.callshield.data.model.** { *; }
-keep class com.sysadmindoc.callshield.data.local.** { *; }

# Moshi JSON serialization uses KSP-generated adapters (@JsonClass(generateAdapter = true));
# Moshi bundles its own consumer shrinker rules for generated *JsonAdapter classes.
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}
-keepclasseswithmembers class * {
    @com.squareup.moshi.* <methods>;
}

# Campaign detection singleton
-keep class com.sysadmindoc.callshield.data.CampaignDetector { *; }

# GBT model tree data class (parsed dynamically)
-keep class com.sysadmindoc.callshield.data.SpamMLScorer$GbtTree { *; }

# Keep widgets. Services and receivers are kept by the manifest, workers by WorkManager's own rules.
-keep class com.sysadmindoc.callshield.ui.widget.** { *; }

# Imported language files look strings and plurals up by resource name, reading
# these R classes' fields by reflection (i18n/LanguageFileCatalog.kt).
-keep class com.sysadmindoc.callshield.R$string { public static <fields>; }
-keep class com.sysadmindoc.callshield.R$plurals { public static <fields>; }
