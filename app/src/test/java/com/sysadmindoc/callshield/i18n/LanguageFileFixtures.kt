package com.sysadmindoc.callshield.i18n

import org.json.JSONObject

/** Russian text for a few strings and a plural, with the four forms Russian needs. */
internal val RUSSIAN: Map<String, Any> =
    linkedMapOf(
        "settings_language" to "Язык",
        "settings_appearance" to "Оформление",
        "settings_category_actions_summary" to "Настроено: %1\$d",
        "dashboard_scan_unique_numbers_scanned" to
            linkedMapOf(
                "one" to "%1\$s номер проверен",
                "few" to "%1\$s номера проверено",
                "many" to "%1\$s номеров проверено",
                "other" to "%1\$s номера проверено",
            ),
    )

/**
 * A language file in AppManagerNG's shape. A map value is a plural's forms;
 * anything else goes in as the entry's translation as is.
 */
internal fun languageFile(
    translations: Map<String, Any?>,
    code: String = "ru",
    name: String = "Русский",
): ByteArray {
    val entries = JSONObject()
    translations.forEach { (key, value) ->
        val translation = if (value is Map<*, *>) JSONObject(value) else value ?: JSONObject.NULL
        entries.put(key, JSONObject().put("translation", translation))
    }
    return JSONObject()
        .put("schema_version", 1)
        .put("language_code", code)
        .put("language_name", name)
        .put("translations", entries)
        .toString()
        .toByteArray(Charsets.UTF_8)
}
