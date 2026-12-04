package com.alfredo.atlas.voice

data class VoiceCandidate(
    val name: String,
    val language: String,
    val country: String,
    val requiresNetwork: Boolean,
    val quality: Int,
    val features: Set<String> = emptySet()
)

object MaleVoiceSelector {

    // Vozes masculinas conhecidas no Google Speech Services (Android/HyperOS) e engines pt-BR
    private val MALE_TOKENS = listOf(
        "pt-br-x-ptd",
        "pt-br-x-pte",
        "ptd-local",
        "pte-local",
        "ptd-network",
        "pte-network",
        "male",
        "masc",
        "ricardo",
        "felipe",
        "antonio",
        "daniel",
        "fabio",
        "humberto",
        "nicolau",
        "bruno",
        "carlos"
    )

    private val FEMALE_TOKENS = listOf(
        "female",
        "fem",
        "pt-br-x-afs",
        "pt-br-x-ptf",
        "pt-br-x-ptg",
        "afs-local",
        "vitoria",
        "camila",
        "maria",
        "francisca",
        "thalita",
        "yara",
        "leticia"
    )

    fun isExplicitlyMale(candidate: VoiceCandidate): Boolean {
        val haystack = buildHaystack(candidate)
        if (FEMALE_TOKENS.any { haystack.contains(it) } && !haystack.contains("ptd") && !haystack.contains("pte")) {
            return false
        }
        return MALE_TOKENS.any { haystack.contains(it) }
    }

    fun selectBestMalePtBrVoice(candidates: List<VoiceCandidate>): VoiceCandidate? {
        val portuguese = candidates.filter { it.language.equals("pt", ignoreCase = true) }
        if (portuguese.isEmpty()) return null

        val explicitMales = portuguese.filter { isExplicitlyMale(it) }
        if (explicitMales.isEmpty()) return null

        return explicitMales.maxWithOrNull(
            compareBy<VoiceCandidate> { it.country.equals("BR", ignoreCase = true) }
                .thenBy { !it.requiresNetwork }
                .thenBy { it.name.lowercase().contains("ptd") }
                .thenBy { it.quality }
        )
    }

    private fun buildHaystack(candidate: VoiceCandidate): String {
        return (candidate.name + " " + candidate.features.joinToString(" ")).lowercase()
    }
}
