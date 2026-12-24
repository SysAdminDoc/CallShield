package com.sysadmindoc.callshield.ui.screens.more

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.ui.theme.*
import java.util.Locale

@Composable
fun ChangelogScreen() {
    // The release history runs to dozens of versions, so it starts folded and
    // the latest release gets the page.
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val historyState =
        stringResource(if (showHistory) R.string.accessibility_state_expanded else R.string.accessibility_state_collapsed)
    val configuration = LocalConfiguration.current
    val notesNeedLanguageLine = remember(configuration) { releaseNotesNeedLanguageLine(configuration) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.changelog_heading),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = CatText,
            )
            Text(stringResource(R.string.changelog_intro), style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
            if (notesNeedLanguageLine) {
                Text(stringResource(R.string.changelog_notes_in_english), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionHeader(stringResource(R.string.changelog_latest_release), CatGreen)
        Spacer(Modifier.height(12.dp))
        VersionEntry(
            "1.16.0",
            "Speaker on answer, staying installed and sealed reports",
            isLatest = true,
            date = "December 12, 2026",
            summary = "Senior care can move an answered call from someone you know to the speaker, the Caregiver card can keep CallShield from being removed, and the spam reports you send are sealed before they're stored.",
            changes =
                listOf(
                    "Senior care can put an answered call from a contact or a trusted number on speaker, and leaves a headset alone",
                    "The Caregiver card can keep CallShield on the phone, so Force stop and uninstall stay greyed out until the switch is off",
                    "Spam reports are encrypted before they're stored, and the number no longer shows in the public report files",
                    "The database holds 51,678 numbers",
                ),
        )
        Spacer(Modifier.height(14.dp))
        LedgerCard(
            onClick = { showHistory = !showHistory },
            modifier = Modifier.fillMaxWidth().semantics { stateDescription = historyState },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PremiumIconTile(
                    icon = Icons.Default.History,
                    color = CatSubtext,
                    size = 36.dp,
                    iconSize = 20.dp,
                    showContainer = true,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.changelog_older_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = CatText,
                    )
                    Text(
                        stringResource(R.string.changelog_older_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
                Icon(
                    if (showHistory) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = CatOverlay,
                )
            }
        }
        AnimatedVisibility(visible = showHistory) {
            Column(modifier = Modifier.padding(top = 14.dp)) {
                CHANGELOG_HISTORY.forEach { release ->
                    VersionEntry(
                        version = release.version,
                        title = release.title,
                        isLast = release.isLast,
                        date = release.date,
                        summary = release.summary,
                        changes = release.changes,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        AboutCallShieldCard()
    }
}

/**
 * The release notes are the published changelog, so they stay English. When
 * the app's text is in another language, What's new says so above them. The
 * language is the one language files read: the per-app language when one is
 * picked, else the configuration's first locale.
 */
internal fun releaseNotesNeedLanguageLine(configuration: Configuration): Boolean {
    val shown = LanguageFiles.shownLocale(configuration) ?: return false
    return shown.language != Locale.ENGLISH.language
}

@Composable
private fun AboutCallShieldCard() {
    PremiumCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(stringResource(R.string.changelog_about_title), CatGreen)
            Text(
                stringResource(R.string.changelog_about_body),
                style = MaterialTheme.typography.bodyMedium,
                color = CatText,
            )
            Text(
                "v${BuildConfig.VERSION_NAME} · ${stringResource(R.string.more_license)}",
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
            )
        }
    }
}

@Composable
fun VersionEntry(
    version: String,
    title: String = "",
    isLatest: Boolean = false,
    isLast: Boolean = false,
    date: String = "",
    summary: String = "",
    changes: List<String>,
) {
    val accentColor = if (isLatest) CatGreen else CatSubtext

    if (isLatest) {
        LedgerCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = CatGreen,
                        modifier = Modifier.size(48.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "v$version",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = CatGreen,
                            )
                            Spacer(Modifier.width(10.dp))
                            StatusPill(stringResource(R.string.changelog_latest), CatGreen)
                        }
                        if (date.isNotBlank()) {
                            Text(date, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                        }
                    }
                }
                Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = CatText)
                if (summary.isNotBlank()) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                }
                GradientDivider()
                changes.forEachIndexed { index, change ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = if (index == 0) CatGreen else CatOverlay,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(change, style = MaterialTheme.typography.bodyMedium, color = CatText)
                    }
                }
            }
        }
        return
    }

    Row(modifier = Modifier.fillMaxWidth()) {
        // Timeline rail
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(32.dp),
        ) {
            // Dot
            Box(
                modifier =
                    Modifier
                        .size(if (isLatest) 14.dp else 10.dp)
                        .clip(CircleShape)
                        .background(accentColor),
            )
            // Vertical line
            if (!isLast) {
                Box(
                    modifier =
                        Modifier
                            .width(2.dp)
                            .weight(1f, fill = true)
                            .background(CatMuted.copy(alpha = 0.3f)),
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        // Content card
        PremiumCard(
            modifier = Modifier.weight(1f).padding(bottom = 12.dp),
            accentColor = if (isLatest) CatGreen else null,
            cornerRadius = ShapeLg,
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "v$version",
                        style =
                            MaterialTheme.typography.titleMedium.copy(
                                letterSpacing = 0.sp,
                            ),
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                    )
                    if (isLatest) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = CatGreen.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                stringResource(R.string.changelog_latest),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        letterSpacing = 0.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                color = CatGreen,
                            )
                        }
                    }
                }
                if (date.isNotBlank()) {
                    Text(date, style = MaterialTheme.typography.labelSmall, color = CatOverlay)
                }
                if (title.isNotEmpty()) {
                    Text(title, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                }
                Spacer(Modifier.height(8.dp))
                GradientDivider(color = accentColor)
                Spacer(Modifier.height(8.dp))
                changes.forEach { change ->
                    Row(modifier = Modifier.padding(vertical = 2.dp)) {
                        Box(
                            modifier =
                                Modifier
                                    .padding(top = 6.dp)
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(CatMuted),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(change, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                    }
                }
            }
        }
    }
}
