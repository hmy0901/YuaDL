package com.hmy0901.yuadl.core.updater

/**
 * Strict SemVer 2.0.0 parser & comparator with monotonic Android versionCode derivation.
 *
 * Monotonic versionCode formula:
 *   major * 1_000_000 + minor * 10_000 + patch * 100 + stageOffset
 * where:
 *   alpha.N -> 0 (or N capped) — note beta.1 = 1, beta.2 = 2, ..., rc.1 = 71, stable = 99
 * Examples:
 *   0.1.0-beta.1 -> 10001
 *   0.1.0-beta.2 -> 10002
 *   0.1.0-rc.1   -> 10071
 *   0.1.0        -> 10099
 *   0.1.1-beta.1 -> 10101
 *   0.2.0        -> 20099
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null
) : Comparable<SemVer> {

    val isPreRelease: Boolean get() = !preRelease.isNullOrBlank()

    fun toVersionCode(): Int {
        val stage = when {
            preRelease.isNullOrBlank() -> 99
            else -> {
                val lower = preRelease.lowercase()
                val num = Regex("""(\d+)$""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                when {
                    lower.startsWith("rc") -> (70 + num).coerceIn(71, 98)
                    lower.startsWith("beta") -> num.coerceIn(1, 69)
                    lower.startsWith("alpha") -> num.coerceIn(1, 19)
                    else -> num.coerceIn(1, 69)
                }
            }
        }
        return major * 1_000_000 + minor * 10_000 + patch * 100 + stage
    }

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)

        val a = preRelease
        val b = other.preRelease
        if (a == null && b == null) return 0
        if (a == null) return 1 // Stable > pre-release of same version
        if (b == null) return -1

        val aParts = a.split('.')
        val bParts = b.split('.')
        val max = maxOf(aParts.size, bParts.size)
        for (i in 0 until max) {
            val ap = aParts.getOrNull(i) ?: return -1
            val bp = bParts.getOrNull(i) ?: return 1
            val ai = ap.toIntOrNull()
            val bi = bp.toIntOrNull()
            val cmp = when {
                ai != null && bi != null -> ai.compareTo(bi)
                ai != null -> -1 // Numeric identifiers have lower precedence than non-numeric
                bi != null -> 1
                else -> ap.compareTo(bp)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    override fun toString(): String = buildString {
        append("$major.$minor.$patch")
        if (!preRelease.isNullOrBlank()) {
            append('-')
            append(preRelease)
        }
    }

    companion object {
        private val semverRegex = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")

        fun parse(raw: String): SemVer? {
            val m = semverRegex.matchEntire(raw.trim()) ?: return null
            return SemVer(
                major = m.groupValues[1].toIntOrNull() ?: return null,
                minor = m.groupValues[2].toIntOrNull() ?: return null,
                patch = m.groupValues[3].toIntOrNull() ?: return null,
                preRelease = m.groupValues[4].takeIf { it.isNotBlank() }
            )
        }
    }
}
