package com.sysadmindoc.callshield.data

import android.content.Context
import com.sysadmindoc.callshield.data.remote.GitHubDataSource
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.CallerIdentitySignals
import com.sysadmindoc.callshield.util.HotFeedFreshness
import com.sysadmindoc.callshield.util.filterAsciiDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import javax.inject.Inject
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Observable outcome of the most recent model load/sync — lets a silent
 * detection-quality regression (a corrupt GBT payload falling back to logistic
 * regression) become visible instead of failing quietly.
 */
enum class ModelHealth {
    /** No load attempted yet. */
    UNINITIALIZED,

    /** Gradient-boosted-tree ensemble active (best). */
    GBT_ACTIVE,

    /** Logistic-regression model active — an intended v2/LR model. */
    LR_ACTIVE,

    /** A v3 GBT model was declared but its trees failed to parse — running LR. */
    DEGRADED_TO_LR,

    /** Payload could not be parsed at all; the previous model was kept. */
    PARSE_FAILED,

    /** No usable model found; built-in default weights are in use. */
    DEFAULTS,
}

/** True when [json] declares a v3+ gradient-boosted-tree model. */
internal fun jsonDeclaresGbt(json: String): Boolean {
    val version =
        Regex(""""version"\s*:\s*(\d+)""")
            .find(json)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull() ?: 2
    val type = Regex(""""model_type"\s*:\s*"(\w+)"""").find(json)?.groupValues?.get(1) ?: ""
    return version >= 3 && type == "gbt"
}

/**
 * True when [candidate] is an older model than [installed], by the `generated`
 * stamp the trainer writes. A signature proves who made a model, not that it's
 * the latest, so a genuine older copy (served by a mirror, or by anyone once
 * pinning fails) must not replace a newer one. Stamps began with this check,
 * so an unstamped model is older than any stamped one; with no stamp on the
 * installed model there is nothing to compare against.
 */
internal fun isOlderModel(
    candidate: String,
    installed: String,
): Boolean {
    val installedAt = modelGeneratedAt(installed)
    if (installedAt <= 0L) return false
    return modelGeneratedAt(candidate) < installedAt
}

private fun modelGeneratedAt(json: String): Long = HotFeedFreshness.publishedAtMillis(Regex(""""generated"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1))

/** Classify a load/sync outcome into a [ModelHealth] (pure, for testability). */
internal fun modelHealthFor(
    parseSucceeded: Boolean,
    usingGbt: Boolean,
    declaredGbt: Boolean,
): ModelHealth =
    when {
        !parseSucceeded -> ModelHealth.PARSE_FAILED
        usingGbt -> ModelHealth.GBT_ACTIVE
        declaredGbt -> ModelHealth.DEGRADED_TO_LR
        else -> ModelHealth.LR_ACTIVE
    }

/**
 * Detection Layer 15 — On-Device ML Spam Scorer (v3: Gradient-Boosted Trees)
 *
 * Scores incoming numbers using either:
 *   - A gradient-boosted tree (GBT) ensemble (version 3 model), or
 *   - A logistic regression fallback (version 2, or if GBT parsing fails)
 *
 * No TFLite or heavy ML libraries needed — pure Kotlin inference on 20 features
 * runs in microseconds on any Android device.
 *
 * The model is stored in data/spam_model_weights.json on GitHub and
 * synced locally via SyncWorker. Falls back to the bundled initial
 * weights if the sync hasn't happened yet.
 *
 * Features (all derived locally, no network calls):
 *  1.  toll_free              — 800/888/877/etc. prefix
 *  2.  high_spam_npa          — area code in high FTC/FCC complaint set
 *  3.  voip_range             — NPA-NXX in known high-spam VoIP carrier range
 *  4.  repeated_digits_ratio  — fraction occupied by most-common digit
 *  5.  sequential_asc_ratio   — ascending sequential pairs / 9
 *  6.  all_same_digit         — all 10 digits identical
 *  7.  nxx_555                — exchange is 555 (unassigned test numbers)
 *  8.  last4_zero             — last 4 digits are 0000
 *  9.  invalid_nxx            — NXX starts with 0 or 1 (NANP-invalid, often spoofed)
 *  10. subscriber_all_same    — last 4 digits all the same digit (9999, 1111)
 *  11. alternating_pattern    — even/odd positions each uniform but differ (5050505050)
 *  12. sequential_desc_ratio  — descending sequential pairs / 9
 *  13. nxx_below_200          — NXX integer < 200 (often unassigned ranges)
 *  14. low_digit_entropy      — fewer than 4 distinct digits in full number
 *  15. subscriber_sequential  — last 4 form a complete ascending/descending run (1234, 9876)
 *  16. time_of_day_sin        — sin(2π * hour/24) cyclical time encoding
 *  17. time_of_day_cos        — cos(2π * hour/24) cyclical time encoding
 *  18. geographic_distance    — caller's area code differs from user's by >200 numerically
 *  19. short_number           — number has fewer than 7 digits (short codes)
 *  20. plus_one_prefix        — number starts with +1 (US/Canada)
 *
 * Threshold: read from the weights file ("threshold", 0.648465 in the model
 * shipped today). 0.7 applies only to the built-in defaults or a file that
 * omits the field.
 */
class SpamMLScorer
    @Inject
    constructor() {
        private val tollFreePrefixes = setOf("800", "888", "877", "866", "855", "844", "833")

        /** Features that only restate the area code; see [areaNeutralScore]. */
        private val areaCodeFeatureIndices =
            listOf("toll_free", "high_spam_npa", "geographic_distance")
                .map { SPAM_ML_FEATURE_NAMES.indexOf(it) }
                .filter { it >= 0 }
                .toIntArray()
        private val highSpamNpas =
            setOf(
                "800",
                "888",
                "877",
                "866",
                "855",
                "844",
                "833",
                "202",
                "213",
                "310",
                "323",
                "347",
                "404",
                "415",
                "512",
                "617",
                "646",
                "702",
                "713",
                "718",
                "786",
                "813",
                "832",
                "917",
                "929",
            )
        internal val highSpamVoipNpanxx =
            setOf(
                "201984",
                "201985",
                "201986",
                "201987",
                "202555",
                "206455",
                "206456",
                "206457",
                "213226",
                "213260",
                "213555",
                "226506",
                "226507",
                "226508",
                "226509",
                "310400",
                "310555",
                "312320",
                "312454",
                "312455",
                "323555",
                "346570",
                "347555",
                "365234",
                "365235",
                "365236",
                "365237",
                "365238",
                "365239",
                "365240",
                "365241",
                "365242",
                "365243",
                "404400",
                "404430",
                "404555",
                "415320",
                "415523",
                "415524",
                "415525",
                "415526",
                "415555",
                "437370",
                "437371",
                "437372",
                "437373",
                "503555",
                "512555",
                "617286",
                "617453",
                "617555",
                "619320",
                "646320",
                "646397",
                "646398",
                "646399",
                "646555",
                "702320",
                "702555",
                "713291",
                "713555",
                "718555",
                "720320",
                "720420",
                "720421",
                "720660",
                "732412",
                "732413",
                "732414",
                "786555",
                "800289",
                "813555",
                "832555",
                "844258",
                "917555",
                "929555",
            )

        private data class ModelState(
            val useGbt: Boolean,
            val gbtTrees: List<GbtTree>?,
            val gbtLearningRate: Double,
            val gbtInitialScore: Double,
            val weights: DoubleArray?,
            val bias: Double,
            val threshold: Double,
            val generatedAt: Long = 0L,
        )

        /** Result of a single scoring pass — used to avoid double work on the hot path. */
        data class Verdict(
            val score: Double,
            val confidence: Int,
            val isSpam: Boolean,
        )

        // ── Atomic model state ───────────────────────────────────────────
        // All model parameters live in a single immutable ModelState object.
        // Reads grab the reference once (guaranteed atomic for object refs on
        // JVM), so score() never sees a half-updated model during syncWeights().
        @Volatile
        private var state: ModelState = defaultModelState()

        @Volatile
        private var _modelHealth: ModelHealth = ModelHealth.UNINITIALIZED

        /** Health of the most recent model load/sync (for diagnostics/logging). */
        val modelHealth: ModelHealth get() = _modelHealth

        private fun logDegradedModel(source: String) {
            android.util.Log.w("SpamMLScorer", "Model $source degraded: $_modelHealth")
        }

        /**
         * A single decision tree in the GBT ensemble.
         * Arrays follow scikit-learn's internal tree format:
         *   - feature[i]: feature index to split on (-2 = leaf)
         *   - threshold[i]: split threshold
         *   - childrenLeft[i]: left child node index (-1 = no child)
         *   - childrenRight[i]: right child node index (-1 = no child)
         *   - value[i]: leaf value (only meaningful when feature[i] == -2)
         */
        private data class GbtTree(
            val feature: IntArray,
            val threshold: DoubleArray,
            val childrenLeft: IntArray,
            val childrenRight: IntArray,
            val value: DoubleArray,
        )

        /**
         * Load model weights from the locally-cached weights file.
         * Falls back to bundled initial weights, then to default heuristic weights.
         *
         * Atomic: the current model is only replaced when a new one parses
         * successfully, so a corrupt cache file can never regress to defaults
         * when a working bundled model is available.
         */
        fun loadWeights(context: Context) {
            try {
                // Best-effort sweep of an orphan .tmp file from a prior
                // persistModelJson() that was killed between writeText and
                // renameTo. Ignored if persistModelJson is mid-flight: it
                // will re-create the file on its next write.
                runCatching {
                    val stale = File(context.filesDir, "spam_model_weights.json.tmp")
                    if (stale.exists()) stale.delete()
                }

                val file = File(context.filesDir, "spam_model_weights.json")
                if (file.exists()) {
                    val json = file.readText()
                    val parsed = parseModel(json)
                    if (parsed != null) {
                        val current = state
                        if (current.generatedAt > 0L && parsed.generatedAt < current.generatedAt) return
                        state = parsed
                        recordModelHealth(json, parsed, "cache")
                        return
                    }
                }

                val bundled = GitHubDataSource.readBundledAsset(context, GitHubDataSource.BUNDLED_MODEL_WEIGHTS_ASSET)
                if (bundled.isSuccess) {
                    val json = bundled.getOrThrow()
                    val parsed = parseModel(json)
                    if (parsed != null) {
                        val current = state
                        if (current.generatedAt > 0L && parsed.generatedAt < current.generatedAt) return
                        state = parsed
                        recordModelHealth(json, parsed, "bundled")
                        return
                    }
                }

                // Only fall all the way back to defaults if we have nothing at all.
                state = defaultModelState()
                _modelHealth = ModelHealth.DEFAULTS
                logDegradedModel("load")
            } catch (_: Exception) {
                state = defaultModelState()
                _modelHealth = ModelHealth.DEFAULTS
            }
        }

        private fun recordModelHealth(
            json: String,
            parsed: ModelState,
            source: String,
        ) {
            _modelHealth = modelHealthFor(parseSucceeded = true, usingGbt = parsed.useGbt, declaredGbt = jsonDeclaresGbt(json))
            if (_modelHealth == ModelHealth.DEGRADED_TO_LR) logDegradedModel(source)
        }

        /**
         * Download updated model weights from GitHub and save locally.
         * Called from SyncWorker after the main database sync.
         */
        suspend fun syncWeights(context: Context) =
            withContext(Dispatchers.IO) {
                try {
                    val remote = GitHubDataSource().fetchModelWeightsJson().getOrNull()
                    // The bundled asset may only bootstrap a device with no model
                    // yet. Using it as a fetch-failure fallback overwrote a newer
                    // synced model — in memory and on disk — every time a sync ran
                    // while GitHub was unreachable, silently regressing detection
                    // quality until the next successful fetch.
                    val body =
                        remote ?: run {
                            val hasModel =
                                File(context.filesDir, "spam_model_weights.json").exists() ||
                                    _modelHealth != ModelHealth.DEFAULTS
                            if (hasModel) {
                                return@withContext
                            }
                            GitHubDataSource
                                .readBundledAsset(context, GitHubDataSource.BUNDLED_MODEL_WEIGHTS_ASSET)
                                .getOrNull()
                        }

                    val json = body ?: return@withContext

                    // Parse first, only touch state + disk on success. This keeps the
                    // running model intact if the remote payload is corrupted and
                    // prevents transient blips where isSpam() would see defaults.
                    val parsed = parseModel(json)
                    if (parsed == null) {
                        // Malformed payload — keep the previous model, but record
                        // and log the failure instead of degrading silently.
                        _modelHealth = ModelHealth.PARSE_FAILED
                        logDegradedModel("sync")
                        return@withContext
                    }
                    val installed =
                        File(context.filesDir, "spam_model_weights.json").takeIf { it.exists() }?.readText()
                            ?: GitHubDataSource.readBundledAsset(context, GitHubDataSource.BUNDLED_MODEL_WEIGHTS_ASSET).getOrNull()
                    if (installed != null && isOlderModel(json, installed)) {
                        // Keep the newer model already in use.
                        return@withContext
                    }
                    state = parsed
                    recordModelHealth(json, parsed, "sync")
                    persistModelJson(context, json)
                } catch (_: Exception) {
                }
            }

        /**
         * Score a number. Returns 0.0–1.0 probability of spam.
         * Returns -1.0 if weights not loaded or number format invalid.
         *
         * Thread-safe: reads [state] once (atomic ref read on JVM) so the
         * entire scoring pass uses a consistent snapshot even if syncWeights()
         * is swapping the model on another thread.
         */
        fun score(number: String): Double = scoreWith(number, state)

        /**
         * Returns true if this number should be flagged as spam by the ML layer.
         * Only returns true at a high-confidence threshold to minimize false positives.
         */
        fun isSpam(number: String): Boolean = verdict(number).isSpam

        /** ML spam confidence as 0–100 integer for display. */
        fun confidence(number: String): Int = verdict(number).confidence

        /**
         * Single-call verdict — feature extraction, tree traversal, and
         * threshold comparison happen once over a consistent [state] snapshot.
         *
         * The call-screening hot path previously called [isSpam] followed by
         * [confidence], which repeated the entire scoring pipeline. Callers on
         * the 5-second deadline should use this instead.
         */
        fun verdict(
            number: String,
            callerIdentity: CallerIdentity? = null,
        ): Verdict {
            val snap = state
            val rawScore = scoreWith(number, snap)
            val s = CallerIdentitySignals.adjustProbability(rawScore, callerIdentity)
            val clamped = if (s < 0.0) 0.0 else s.coerceAtMost(1.0)
            return Verdict(
                score = s,
                confidence = (clamped * 100).toInt(),
                isSpam = s >= snap.threshold,
            )
        }

        /**
         * The model's call for [number] at a fixed [hourOfDay], so a self-check
         * doesn't depend on the clock if a model ever uses the time features.
         * [useLogisticFallback] scores with the fallback model even while the
         * trees are loaded, which only the contract tests need.
         */
        internal fun isSpamAtHour(
            number: String,
            hourOfDay: Int,
            useLogisticFallback: Boolean = false,
        ): Boolean {
            val snap = state
            val features = extractFeaturesAtHour(number, hourOfDay) ?: return false
            return areaNeutralScore(features, snap, useLogisticFallback) >= snap.threshold
        }

        /** Score using a specific model snapshot. */
        private fun scoreWith(
            number: String,
            snap: ModelState,
        ): Double {
            val features = extractFeatures(number).takeIf { it.isNotEmpty() } ?: return -1.0
            return areaNeutralScore(features, snap, useLogisticFallback = false)
        }

        /**
         * The model's score with the area code taken out of the decision.
         *
         * The v3 training set drew every clean number from 20 area codes
         * (`LEGIT_NPAS` in scripts/train_spam_model.py), so the trees and the
         * fallback learned that a toll-free number, or one from any code in
         * [highSpamNpas], is spam whatever its digits: every random 833, 415 or
         * 646 number scored about 0.99, and a toll-free order-status text was
         * blocked at 99% (discussion #9). The fallback's only real weights are
         * those three area-code features.
         *
         * The same digits are scored again with toll_free, high_spam_npa and
         * geographic_distance at their clean value, and the lower score stands.
         * An area code alone can then never reach the threshold, while a number
         * whose digits carry the verdict (an invalid exchange, a repeated
         * subscriber block) still does. Measured on the shipped model,
         * 2026-11-30: random NANP numbers flagged 10.5% before and 0.1% after,
         * database rows 31.1% and 0.3%.
         */
        private fun areaNeutralScore(
            features: DoubleArray,
            snap: ModelState,
            useLogisticFallback: Boolean,
        ): Double {
            val raw = scoreFeatures(features, snap, useLogisticFallback)
            if (raw < 0.0) return raw
            val neutral = features.copyOf()
            for (index in areaCodeFeatureIndices) {
                if (index < neutral.size) neutral[index] = 0.0
            }
            return minOf(raw, scoreFeatures(neutral, snap, useLogisticFallback))
        }

        /** Score a deterministic contract vector with either shipped model path. */
        internal fun scoreFeaturesForContract(
            features: DoubleArray,
            useLogisticFallback: Boolean,
        ): Double = scoreFeatures(features, state, useLogisticFallback)

        private fun scoreFeatures(
            features: DoubleArray,
            snap: ModelState,
            useLogisticFallback: Boolean,
        ): Double {
            if (!useLogisticFallback && snap.useGbt) {
                val trees = snap.gbtTrees
                if (trees != null && trees.isNotEmpty()) {
                    return scoreGbt(
                        features = features,
                        trees = trees,
                        learningRate = snap.gbtLearningRate,
                        initialScore = snap.gbtInitialScore,
                    )
                }
            }
            val w = snap.weights ?: return -1.0
            var z = snap.bias
            val limit = minOf(w.size, features.size)
            for (i in 0 until limit) {
                z += w[i] * features[i]
            }
            return sigmoid(z)
        }

        /**
         * GBT inference: start from sklearn's class-prior log odds, traverse
         * each tree, sum leaf values * learning_rate, then apply sigmoid.
         */
        private fun scoreGbt(
            features: DoubleArray,
            trees: List<GbtTree>,
            learningRate: Double,
            initialScore: Double,
        ): Double {
            var rawScore = initialScore
            for (tree in trees) {
                rawScore += evaluateTree(features, tree) * learningRate
            }
            return sigmoid(rawScore)
        }

        private fun evaluateTree(
            features: DoubleArray,
            tree: GbtTree,
        ): Double {
            var node = 0
            val visited = BooleanArray(tree.feature.size)

            while (node in tree.feature.indices) {
                if (visited[node]) return 0.0
                visited[node] = true

                val featureIdx = tree.feature[node]
                if (featureIdx == GBT_LEAF_NODE) {
                    return tree.value.getOrElse(node) { 0.0 }
                }
                if (featureIdx !in features.indices) return 0.0

                val nextNode =
                    if (features[featureIdx] <= tree.threshold[node]) {
                        tree.childrenLeft[node]
                    } else {
                        tree.childrenRight[node]
                    }
                if (nextNode !in tree.feature.indices) return 0.0
                node = nextNode
            }

            return 0.0
        }

        private fun extractFeatures(number: String): DoubleArray = extractFeaturesAtHour(number, Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) ?: doubleArrayOf()

        /** Deterministic feature extraction used by the cross-language contract tests. */
        internal fun extractFeaturesForContract(
            number: String,
            hourOfDay: Int,
        ): DoubleArray = extractFeaturesAtHour(number, hourOfDay) ?: DoubleArray(SPAM_ML_FEATURE_NAMES.size)

        private fun extractFeaturesAtHour(
            number: String,
            hourOfDay: Int,
        ): DoubleArray? {
            // A "+" number is E.164, and only country code 1 is North American.
            // Stripping the "+" first made any 10-digit international number
            // (Singapore, New Zealand, Belgium, Thailand, Seoul...) look like a
            // NANP one and get scored by a model trained only on NANP rows.
            // Strip exactly the separators Python's extract_features strips, so
            // "(+65) 8123 4567" or "+ 1 415 555 1234" read the same on both sides.
            val compact = number.filterNot { it == ' ' || it == '-' || it == '(' || it == ')' }
            if (compact.startsWith("+") && !compact.startsWith("+1")) return null

            // Check raw number properties before normalizing to 10 digits
            val rawDigits = filterAsciiDigits(number)
            val plusOnePrefix = oneIf(compact.startsWith("+1"))
            val shortNumber = oneIf(rawDigits.length in 1..6)

            var digits = rawDigits
            if (digits.length == 11 && digits.startsWith("1")) digits = digits.drop(1)
            if (digits.length != 10) return null

            val npa = digits.substring(0, 3)
            val nxx = digits.substring(3, 6)
            val sub = digits.substring(6) // last 4
            val npanxx = digits.substring(0, 6)
            val nxxInt = nxx.toIntOrNull() ?: 0

            // ── Features 1–8 (original) ──────────────────────────────────
            val tollFree = oneIf(npa in tollFreePrefixes)
            val highSpamNpa = oneIf(npa in highSpamNpas)
            val voipRange = oneIf(npanxx in highSpamVoipNpanxx)

            val digitCounts = digits.groupingBy { it }.eachCount()
            val repeatedRatio = (digitCounts.values.maxOrNull() ?: 1) / 10.0

            val seqAsc = (0 until 9).count { digits[it + 1].digitToInt() == digits[it].digitToInt() + 1 }
            val seqAscRatio = seqAsc / 9.0

            val allSame = oneIf(digits.toSet().size == 1)
            val is555 = oneIf(nxx == "555")
            val last4Zero = oneIf(sub == "0000")

            // ── Features 9–15 ───────────────────────────────────────────
            // NXX must start with 2–9 in NANP; 0 or 1 = spoofed/invalid
            val invalidNxx = oneIf(nxx.firstOrNull().let { it == '0' || it == '1' })

            // Subscriber (last 4) all same digit: 9999, 1111, etc.
            val subAllSame = oneIf(sub.toSet().size == 1)

            // Alternating: even-indexed and odd-indexed digits are each uniform
            // but different from each other (e.g. 5050505050, 1212121212)
            val evenSet = (0 until 10 step 2).map { digits[it] }.toSet()
            val oddSet = (1 until 10 step 2).map { digits[it] }.toSet()
            val alternating = oneIf(evenSet.size == 1 && oddSet.size == 1 && evenSet != oddSet)

            val seqDesc = (0 until 9).count { digits[it + 1].digitToInt() == digits[it].digitToInt() - 1 }
            val seqDescRatio = seqDesc / 9.0

            // NXX below 200 — many unassigned or rarely-used-legitimately ranges
            val nxxBelow200 = oneIf(nxxInt < 200)

            // Low entropy — fewer than 4 distinct digits in the entire number
            val lowEntropy = oneIf(digitCounts.size < 4)

            // Subscriber sequential — last 4 form a fully ascending or descending run
            val subAsc = (0 until 3).count { sub[it + 1].digitToInt() == sub[it].digitToInt() + 1 }
            val subDesc = (0 until 3).count { sub[it + 1].digitToInt() == sub[it].digitToInt() - 1 }
            val subSeq = oneIf(subAsc == 3 || subDesc == 3)

            // ── Features 16–20 (behavioral & temporal) ──────────────────
            // Cyclical time-of-day encoding. Production passes the device hour;
            // the contract test passes an explicit hour for deterministic parity.
            val hour = hourOfDay.coerceIn(0, 23)
            val timeAngle = 2.0 * Math.PI * hour / 24.0
            val timeSin = sin(timeAngle)
            val timeCos = cos(timeAngle)

            // "geographic_distance" feature (model position 18). NOTE: this is
            // NOT true user-relative geographic distance — NPA codes are not
            // ordered by geography. It is a coarse proxy: whether the caller's
            // NPA is numerically far (>200) from a fixed central reference
            // (312). It applies to every syntactically scoreable NANP NPA so
            // Kotlin and the Python trainer share the same feature contract.
            // A genuinely user-relative feature (distance from the user's home
            // area code) is roadmap item 2.2.4; the feature name/position is
            // kept stable so existing trained model weights stay valid.
            val callerNpa = npa.toIntOrNull() ?: 0
            val geoDist = oneIf(kotlin.math.abs(callerNpa - REFERENCE_NPA) > 200)

            return doubleArrayOf(
                tollFree,
                highSpamNpa,
                voipRange,
                repeatedRatio,
                seqAscRatio,
                allSame,
                is555,
                last4Zero,
                invalidNxx,
                subAllSame,
                alternating,
                seqDescRatio,
                nxxBelow200,
                lowEntropy,
                subSeq,
                // New behavioral & temporal features (16–20)
                timeSin,
                timeCos,
                geoDist,
                shortNumber,
                plusOnePrefix,
            )
        }

        /** A yes/no feature as the model reads it: 1.0 or 0.0. */
        private fun oneIf(condition: Boolean): Double = if (condition) 1.0 else 0.0

        private fun sigmoid(x: Double): Double =
            if (x >= 0) {
                1.0 / (1.0 + exp(-x))
            } else {
                val e = exp(x)
                e / (1.0 + e)
            }

        private fun defaultModelState(): ModelState =
            ModelState(
                useGbt = false,
                gbtTrees = null,
                gbtLearningRate = 0.1,
                gbtInitialScore = 0.0,
                weights =
                    doubleArrayOf(
                        1.2, // toll_free
                        0.8, // high_spam_npa
                        1.8, // voip_range
                        1.5, // repeated_digits_ratio
                        0.6, // sequential_asc_ratio
                        2.1, // all_same_digit
                        1.4, // nxx_555
                        0.9, // last4_zero
                        2.0, // invalid_nxx
                        1.2, // subscriber_all_same
                        1.8, // alternating_pattern
                        0.5, // sequential_desc_ratio
                        1.0, // nxx_below_200
                        1.5, // low_digit_entropy
                        0.8, // subscriber_sequential
                        0.3, // time_of_day_sin
                        0.3, // time_of_day_cos
                        0.6, // geographic_distance
                        1.0, // short_number
                        0.1, // plus_one_prefix
                    ),
                bias = -2.5,
                threshold = 0.7,
            )

        /**
         * Pure parser: builds a ModelState from a JSON string without mutating
         * [state]. Returns null if the payload can't be understood at all.
         *
         * Returning the built value instead of committing lets callers avoid a
         * race where a concurrent score() call briefly observes default weights
         * between "oops, bad JSON" and "restore snapshot".
         */
        private fun parseModel(json: String): ModelState? {
            return try {
                val versionMatch = Regex(""""version"\s*:\s*(\d+)""").find(json)
                val modelTypeMatch = Regex(""""model_type"\s*:\s*"(\w+)"""").find(json)
                val thresholdMatch = Regex(""""threshold"\s*:\s*([\d.]+)""").find(json)
                val initialScoreMatch = Regex(""""initial_score"\s*:\s*([-\d.eE]+)""").find(json)

                val version = versionMatch?.groupValues?.get(1)?.toIntOrNull() ?: 2
                val modelType = modelTypeMatch?.groupValues?.get(1) ?: ""
                val parsedThreshold = thresholdMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.7
                val parsedInitialScore = initialScoreMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                val generatedAt = modelGeneratedAt(json)

                if (version >= 3 && !modelFeatureSchemaMatches(json)) return null

                // Always try to load fallback LR weights (used by v2 or as fallback for v3)
                val fallback = parseFallbackWeights(json, version)

                if (version >= 3 && modelType == "gbt") {
                    val trees = parseGbtTreesList(json)
                    if (trees != null) {
                        val lrMatch = Regex(""""learning_rate"\s*:\s*([\d.]+)""").find(json)
                        val lr = lrMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.1
                        return ModelState(
                            useGbt = true,
                            gbtTrees = trees,
                            gbtLearningRate = lr,
                            gbtInitialScore = parsedInitialScore,
                            weights = fallback?.first,
                            bias = fallback?.second ?: -2.5,
                            threshold = parsedThreshold,
                            generatedAt = generatedAt,
                        )
                    }
                }

                if (fallback != null) {
                    return ModelState(
                        useGbt = false,
                        gbtTrees = null,
                        gbtLearningRate = 0.1,
                        gbtInitialScore = 0.0,
                        weights = fallback.first,
                        bias = fallback.second,
                        threshold = parsedThreshold,
                        generatedAt = generatedAt,
                    )
                }

                null
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Parse logistic regression weights from JSON without mutating state.
         * Returns (weights, bias) or null if parsing fails.
         * For v2: reads "weights" array and "bias".
         * For v3: reads "fallback_weights" object and "fallback_bias".
         */
        internal fun parseFallbackWeights(
            json: String,
            version: Int,
        ): Pair<DoubleArray, Double>? {
            if (version >= 3) {
                // v3 stores LR weights as fallback_weights object: {"feature_name": weight, ...}
                val fbWeightsMatch = Regex(""""fallback_weights"\s*:\s*\{([^}]+)\}""").find(json)
                val fbBiasMatch = Regex(""""fallback_bias"\s*:\s*([-\d.eE]+)""").find(json)

                if (fbWeightsMatch != null) {
                    val pairs =
                        Regex(""""(\w+)"\s*:\s*([-\d.eE]+)""")
                            .findAll(fbWeightsMatch.groupValues[1])
                            .map { it.groupValues[1] to it.groupValues[2].toDouble() }
                            .toMap()

                    val featureNames = SPAM_ML_FEATURE_NAMES
                    // Count how many of the named weights were actually present
                    // in the parsed block. The old guard checked
                    // `parsedWeights.size >= 15`, but `featureNames.map { ... }`
                    // always yields exactly 20 entries, so that guard was always
                    // true — a `fallback_weights` block whose keys failed to
                    // parse silently produced an all-zero LR (constant output,
                    // never spam). Require a minimum count of *present* named
                    // weights instead so a malformed block is rejected here and
                    // falls through to the v2-style / null path.
                    val presentCount = featureNames.count { pairs.containsKey(it) }
                    val parsedWeights = featureNames.map { pairs[it] ?: 0.0 }.toDoubleArray()

                    if (presentCount >= MIN_FALLBACK_NAMED_WEIGHTS) {
                        val bias = fbBiasMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: -2.5
                        return parsedWeights to bias
                    }
                }
                // If fallback_weights parsing fails, try v2-style as last resort
            }

            // v2-style: "weights": [array] and "bias": value.
            // The leading `"` in the pattern anchors on the key boundary so this
            // never eats v3's "fallback_weights" or tree "value" arrays.
            val weightsMatch = Regex(""""weights"\s*:\s*\[([^\]]+)]""").find(json)
            val biasMatch = Regex(""""bias"\s*:\s*([-\d.eE]+)""").find(json)

            val parsedWeights =
                weightsMatch
                    ?.groupValues
                    ?.get(1)
                    ?.split(",")
                    ?.mapNotNull { it.trim().toDoubleOrNull() }
                    ?.toDoubleArray()

            if (parsedWeights != null && (parsedWeights.size >= 15)) {
                // Backward compat: pad old 15-weight models to 20 with zeros
                val w =
                    if (parsedWeights.size < 20) {
                        parsedWeights + DoubleArray(20 - parsedWeights.size)
                    } else {
                        parsedWeights
                    }
                val bias = biasMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: -2.5
                return w to bias
            }
            return null
        }

        /**
         * Parse the "trees" array from the v3 JSON model.
         * Each tree object has: feature, threshold, children_left, children_right, value
         * (all integer/double arrays).
         *
         * Returns the parsed list, or null if parsing failed.
         */
        private fun parseGbtTreesList(json: String): List<GbtTree>? {
            try {
                val treesStart = json.indexOf("\"trees\"")
                if (treesStart == -1) return null

                val arrStart = json.indexOf('[', treesStart + 7)
                if (arrStart == -1) return null

                val arrEnd = findMatchingBracket(json, arrStart, '[', ']')
                if (arrEnd == -1) return null

                val treesJson = json.substring(arrStart + 1, arrEnd)

                val parsedTrees = mutableListOf<GbtTree>()
                var pos = 0
                while (pos < treesJson.length) {
                    val objStart = treesJson.indexOf('{', pos)
                    if (objStart == -1) break
                    val objEnd = findMatchingBracket(treesJson, objStart, '{', '}')
                    if (objEnd == -1) break

                    val treeObj = treesJson.substring(objStart, objEnd + 1)
                    val tree = parseOneTree(treeObj) ?: return null
                    parsedTrees.add(tree)
                    pos = objEnd + 1
                }

                return parsedTrees.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                return null
            }
        }

        /**
         * Parse a single tree object JSON string into a GbtTree.
         */
        private fun parseOneTree(treeJson: String): GbtTree? {
            val feature = parseIntArray(treeJson, "feature") ?: return null
            val thresh = parseDoubleArray(treeJson, "threshold") ?: return null
            val left = parseIntArray(treeJson, "children_left") ?: return null
            val right = parseIntArray(treeJson, "children_right") ?: return null
            val value = parseDoubleArray(treeJson, "value") ?: return null

            // All arrays must be the same length
            if (feature.size != thresh.size || feature.size != left.size ||
                feature.size != right.size || feature.size != value.size
            ) {
                return null
            }

            return GbtTree(feature, thresh, left, right, value)
        }

        /**
         * Parse a named integer array from a JSON object string.
         * E.g., "feature": [0, 2, -1, -1, 1, -1, -1]
         */
        private fun parseIntArray(
            json: String,
            name: String,
        ): IntArray? {
            val pattern = Regex(""""$name"\s*:\s*\[([^\]]+)]""")
            val match = pattern.find(json) ?: return null
            return match.groupValues[1]
                .split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .toIntArray()
        }

        /**
         * Parse a named double array from a JSON object string.
         * E.g., "threshold": [0.5, 0.5, 0, 0, 0.5, 0, 0]
         */
        private fun parseDoubleArray(
            json: String,
            name: String,
        ): DoubleArray? {
            val pattern = Regex(""""$name"\s*:\s*\[([^\]]+)]""")
            val match = pattern.find(json) ?: return null
            return match.groupValues[1]
                .split(",")
                .mapNotNull { it.trim().toDoubleOrNull() }
                .toDoubleArray()
        }

        /**
         * Find the index of the matching closing bracket for an opening bracket at [startIdx].
         */
        private fun findMatchingBracket(
            s: String,
            startIdx: Int,
            open: Char,
            close: Char,
        ): Int {
            var depth = 0
            var inString = false
            var escape = false
            for (i in startIdx until s.length) {
                val c = s[i]
                when {
                    escape -> {
                        escape = false
                    }

                    c == '\\' -> {
                        escape = true
                    }

                    c == '"' -> {
                        inString = !inString
                    }

                    !inString && c == open -> {
                        depth++
                    }

                    !inString && c == close -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            return -1
        }

        private fun persistModelJson(
            context: Context,
            json: String,
        ) {
            val file = File(context.filesDir, "spam_model_weights.json")
            val tmpFile = File(context.filesDir, "spam_model_weights.json.tmp")
            try {
                tmpFile.writeText(json)
                if (file.exists() && !file.delete()) {
                    file.writeText(json)
                } else if (!tmpFile.renameTo(file)) {
                    file.writeText(json)
                }
            } finally {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            }
        }

        companion object {
            val shared: SpamMLScorer = SpamMLScorer()

            private const val GBT_LEAF_NODE = -2

            /**
             * Fixed reference NPA for the coarse "geographic_distance" feature
             * proxy. Not a real geographic anchor — see the extraction site.
             */
            private const val REFERENCE_NPA = 312

            /**
             * Minimum number of *named* logistic-regression fallback weights
             * that must be present in a v3 `fallback_weights` block before it is
             * accepted. Guards against a malformed block silently producing an
             * all-zero LR (constant output, never spam).
             */
            internal const val MIN_FALLBACK_NAMED_WEIGHTS = 15

            fun loadWeights(context: Context) {
                shared.loadWeights(context)
            }

            suspend fun syncWeights(context: Context) {
                shared.syncWeights(context)
            }

            fun score(number: String): Double = shared.score(number)

            fun isSpam(number: String): Boolean = shared.isSpam(number)

            fun confidence(number: String): Int = shared.confidence(number)

            fun verdict(
                number: String,
                callerIdentity: CallerIdentity? = null,
            ): Verdict = shared.verdict(number, callerIdentity)

            /** Health of the most recent model load/sync. */
            fun modelHealth(): ModelHealth = shared.modelHealth

            internal fun isSpamAtHour(
                number: String,
                hourOfDay: Int,
            ): Boolean = shared.isSpamAtHour(number, hourOfDay)

            // Protection test canaries. Both models must get them right: a phone whose
            // trees fail to load scores with the logistic fallback. The old spam sample
            // (+1 555 555 0000) scored 0.586 against the 0.648 threshold, so the check
            // failed on every phone. scripts/ml_feature_fixtures.json repeats these, and
            // test_ml_feature_contract.py fails a retrain that stops passing them.
            internal const val ML_SPAM_CANARY = "+18002000000"
            internal const val ML_SPAM_CANARY_HOUR = 0
            internal const val ML_CLEAN_CANARY = "2125551234"
            internal const val ML_CLEAN_CANARY_HOUR = 12
        }
    }
