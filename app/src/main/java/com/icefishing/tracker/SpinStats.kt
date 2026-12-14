package com.icefishing.tracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class SpinOutcome(val label: String, val shortTag: String) {
    LEAF_WHITE("LEAF 1 (W)", "W"),
    LEAF_BLUE("LEAF 2 (I)", "I"),
    LIL_BLUES("LIL' BLUES", "B"),
    BIG_ORANGES("BIG ORANGES", "O"),
    HUGE_REDS("HUGE REDS", "R");

    companion object {
        fun fromNameOrNull(name: String): SpinOutcome? =
            entries.firstOrNull { it.name == name }
    }
}

data class SpinRecord(
    val actual: SpinOutcome,
    val predictedBeforeSpin: SpinOutcome?,
    val timestampMs: Long
) {
    val wasHit: Boolean?
        get() = predictedBeforeSpin?.let { it == actual }
}

data class OutcomeSummary(
    val outcome: SpinOutcome,
    val count: Int,
    val percentage: Double,
    val nextProbability: Double,
    val roundsSinceLast: Int?
)

data class PatternInsight(
    val description: String,
    val topCandidate: SpinOutcome,
    val topProbability: Double,
    val probabilities: Map<SpinOutcome, Double>
)

data class SpinReport(
    val totalSpins: Int,
    val evaluatedPredictions: Int,
    val correctPredictions: Int,
    val accuracyPercentage: Double,
    val summaries: List<OutcomeSummary>,
    val insight: PatternInsight,
    val recentTags: List<String>
) {
    fun formatOverlay(): String {
        val accText = if (evaluatedPredictions == 0) {
            "Acc: -- (0/0)"
        } else {
            String.format(
                Locale.US,
                "Acc: %.1f%% (%d/%d)",
                accuracyPercentage,
                correctPredictions,
                evaluatedPredictions
            )
        }
        val nextPct = String.format(Locale.US, "%.1f%%", insight.topProbability)
        val header = "Est Next: ${insight.topCandidate.label} ($nextPct)\n${insight.description}\n$accText"
        if (totalSpins == 0) {
            return "$header\nTotal: 0 | Tap W / I / B / O / R"
        }
        val lines = summaries.joinToString("\n") { s ->
            val pct = String.format(Locale.US, "%.1f%%", s.nextProbability)
            val gap = s.roundsSinceLast?.toString() ?: "-"
            "${s.outcome.shortTag}: ${s.count} ($pct) gap:$gap"
        }
        val recent = recentTags.takeLast(12).joinToString(" ")
        return "$header\nTotal: $totalSpins\n$lines\nLast: $recent"
    }

    fun formatDashboard(): String {
        val accText = if (evaluatedPredictions == 0) {
            "Accuracy: No evaluated rounds yet"
        } else {
            String.format(
                Locale.US,
                "Accuracy: %.1f%% (%d/%d hits)",
                accuracyPercentage,
                correctPredictions,
                evaluatedPredictions
            )
        }
        val sb = StringBuilder()
        sb.appendLine("=== Empirical Stats (Not RNG Guarantee) ===")
        sb.appendLine("Top Historical Candidate: ${insight.topCandidate.label} (${String.format(Locale.US, "%.1f%%", insight.topProbability)})")
        sb.appendLine("Detected Pattern: ${insight.description}")
        sb.appendLine(accText)
        sb.appendLine()
        sb.appendLine("=== Outcome Breakdown (Total: $totalSpins) ===")
        summaries.forEach { s ->
            sb.appendLine(
                String.format(
                    Locale.US,
                    "%-11s | Count:%3d | Hist:%5.1f%% | Next:%5.1f%% | Gap:%s",
                    s.outcome.label,
                    s.count,
                    s.percentage,
                    s.nextProbability,
                    s.roundsSinceLast?.toString() ?: "-"
                )
            )
        }
        sb.appendLine()
        sb.append("Recent 15: ${recentTags.takeLast(15).joinToString(" ").ifEmpty { "-" }}")
        return sb.toString()
    }
}

object PatternAnalyzer {
    /**
     * Computes smoothed empirical transition + frequency probabilities and detects streaks.
     * Note: Independent RNG/wheel outcomes cannot be predicted with certainty.
     */
    fun analyze(history: List<SpinOutcome>): PatternInsight {
        val outcomes = SpinOutcome.entries
        if (history.isEmpty()) {
            val equal = 100.0 / outcomes.size
            val map = outcomes.associateWith { equal }
            return PatternInsight(
                description = "No rounds logged yet",
                topCandidate = SpinOutcome.LEAF_WHITE,
                topProbability = equal,
                probabilities = map
            )
        }

        val total = history.size.toDouble()
        val freqScores = outcomes.associateWith { o ->
            (history.count { it == o } + 1.0) / (total + outcomes.size)
        }

        val last = history.last()
        val transitionCounts = outcomes.associateWith { 1.0 }.toMutableMap()
        var transitionTotal = outcomes.size.toDouble()
        for (i in 0 until history.size - 1) {
            if (history[i] == last) {
                val next = history[i + 1]
                transitionCounts[next] = (transitionCounts[next] ?: 1.0) + 1.0
                transitionTotal += 1.0
            }
        }
        val transitionScores = outcomes.associateWith { o ->
            (transitionCounts[o] ?: 1.0) / transitionTotal
        }

        val rawBlend = outcomes.associateWith { o ->
            0.45 * (freqScores[o] ?: 0.0) + 0.55 * (transitionScores[o] ?: 0.0)
        }
        val sumBlend = rawBlend.values.sum().coerceAtLeast(1e-9)
        val probs = outcomes.associateWith { o -> ((rawBlend[o] ?: 0.0) / sumBlend) * 100.0 }

        val top = probs.maxBy { it.value }
        val streakLen = countTrailingStreak(history)
        val patternText = when {
            streakLen >= 3 -> "${streakLen}x ${last.shortTag} streak"
            history.size >= 4 && isAlternating(history.takeLast(4)) -> "Alternating pattern"
            else -> "Last: ${last.shortTag} (${streakLen}x)"
        }

        return PatternInsight(
            description = patternText,
            topCandidate = top.key,
            topProbability = top.value,
            probabilities = probs
        )
    }

    private fun countTrailingStreak(history: List<SpinOutcome>): Int {
        if (history.isEmpty()) return 0
        val last = history.last()
        var count = 0
        for (i in history.lastIndex downTo 0) {
            if (history[i] == last) count++ else break
        }
        return count
    }

    private fun isAlternating(tail: List<SpinOutcome>): Boolean {
        if (tail.size < 4) return false
        return tail[0] != tail[1] && tail[0] == tail[2] && tail[1] == tail[3]
    }
}

class SpinRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun getRecords(): List<SpinRecord> {
        val raw = prefs.getString(KEY_RECORDS, "[]") ?: "[]"
        val array = JSONArray(raw)
        val result = ArrayList<SpinRecord>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val actual = SpinOutcome.fromNameOrNull(obj.optString("actual")) ?: continue
            val predName = obj.optString("predicted", "")
            val pred = if (predName.isEmpty()) null else SpinOutcome.fromNameOrNull(predName)
            val ts = obj.optLong("ts", 0L)
            result.add(SpinRecord(actual, pred, ts))
        }
        return result
    }

    fun record(outcome: SpinOutcome) {
        val currentRecords = getRecords().toMutableList()
        val historyBefore = currentRecords.map { it.actual }
        val predictedBefore = if (historyBefore.isNotEmpty()) {
            PatternAnalyzer.analyze(historyBefore).topCandidate
        } else {
            null
        }
        currentRecords.add(SpinRecord(outcome, predictedBefore, System.currentTimeMillis()))
        save(currentRecords)
    }

    fun undoLast() {
        val updated = getRecords().toMutableList()
        if (updated.isNotEmpty()) {
            updated.removeAt(updated.lastIndex)
            save(updated)
        }
    }

    fun clear() {
        save(emptyList())
    }

    fun buildReport(): SpinReport {
        val records = getRecords()
        val history = records.map { it.actual }
        val total = history.size
        val insight = PatternAnalyzer.analyze(history)

        val evaluated = records.count { it.wasHit != null }
        val hits = records.count { it.wasHit == true }
        val accuracy = if (evaluated == 0) 0.0 else (hits * 100.0) / evaluated

        val summaries = SpinOutcome.entries.map { outcome ->
            val count = history.count { it == outcome }
            val histPct = if (total == 0) 0.0 else (count * 100.0) / total
            val nextPct = insight.probabilities[outcome] ?: 0.0
            val lastIdx = history.indexOfLast { it == outcome }
            val gap = if (lastIdx == -1) null else (total - 1 - lastIdx)
            OutcomeSummary(outcome, count, histPct, nextPct, gap)
        }

        return SpinReport(
            totalSpins = total,
            evaluatedPredictions = evaluated,
            correctPredictions = hits,
            accuracyPercentage = accuracy,
            summaries = summaries,
            insight = insight,
            recentTags = history.map { it.shortTag }
        )
    }

    private fun save(records: List<SpinRecord>) {
        val array = JSONArray()
        records.forEach { rec ->
            val obj = JSONObject()
            obj.put("actual", rec.actual.name)
            obj.put("predicted", rec.predictedBeforeSpin?.name ?: "")
            obj.put("ts", rec.timestampMs)
            array.put(obj)
        }
        prefs.edit().putString(KEY_RECORDS, array.toString()).apply()
        listeners.forEach { it.invoke() }
    }

    companion object {
        private const val PREFS_NAME = "ice_fishing_spin_history_v4"
        private const val KEY_RECORDS = "records_json"
    }
}
