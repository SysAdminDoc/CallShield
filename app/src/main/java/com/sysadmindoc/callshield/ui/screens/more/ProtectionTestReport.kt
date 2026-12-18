package com.sysadmindoc.callshield.ui.screens.more

import android.content.Context
import android.os.Build
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R

/**
 * The Protection test as plain text, for a bug report or a support reply
 * (#59). It carries what the screen shows for each check (name, result,
 * detail and fix) plus the app and Android versions and the phone model.
 * Every check reports a state or a count, never a phone number, contact or
 * message, so nothing personal goes on the clipboard.
 */
internal fun protectionTestReport(
    context: Context,
    results: List<TestResult>,
    deviceLine: String = protectionTestDeviceLine(context),
): String {
    val (passing, failing) = results.partition { it.passed }
    return buildString {
        appendLine(context.getString(R.string.protection_test_report_title))
        appendLine(deviceLine)
        appendLine(context.getString(R.string.protection_test_tally_description, passing.size, results.size))
        if (failing.isNotEmpty()) {
            appendLine()
            appendLine(context.getString(R.string.protection_test_action_needed))
            // Same order as the screen: required fixes first.
            failing.sortedBy { it.priority.ordinal }.forEach { appendCheck(context, it) }
        }
        if (passing.isNotEmpty()) {
            appendLine()
            appendLine(context.getString(R.string.protection_test_working))
            passing.forEach { appendCheck(context, it) }
        }
    }.trimEnd()
}

internal fun protectionTestDeviceLine(context: Context): String =
    context.getString(
        R.string.protection_test_report_device,
        BuildConfig.VERSION_NAME,
        Build.VERSION.RELEASE,
        Build.VERSION.SDK_INT,
        "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
    )

private fun StringBuilder.appendCheck(
    context: Context,
    result: TestResult,
) {
    val status =
        context.getString(
            when {
                result.passed -> R.string.protection_test_status_ok
                result.priority == TestPriority.Required -> R.string.protection_test_status_fix
                else -> R.string.protection_test_status_review
            },
        )
    appendLine("[$status] ${result.name}: ${result.detail}")
    result.recoveryHint?.takeIf { !result.passed }?.let { hint ->
        appendLine("    " + context.getString(R.string.protection_test_report_fix, hint))
    }
}
