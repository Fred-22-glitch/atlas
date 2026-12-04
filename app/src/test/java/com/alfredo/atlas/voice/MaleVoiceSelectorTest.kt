package com.alfredo.atlas.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaleVoiceSelectorTest {

    @Test
    fun prefersOfflineMalePtBrVoiceOverFemaleAndNetworkVoices() {
        val voices = listOf(
            VoiceCandidate("pt-br-x-afs-local", "pt", "BR", requiresNetwork = false, quality = 400),
            VoiceCandidate("pt-br-x-ptd-network", "pt", "BR", requiresNetwork = true, quality = 500),
            VoiceCandidate("pt-br-x-ptd-local", "pt", "BR", requiresNetwork = false, quality = 400),
            VoiceCandidate("en-us-x-iom-local", "en", "US", requiresNetwork = false, quality = 400)
        )

        val chosen = MaleVoiceSelector.selectBestMalePtBrVoice(voices)
        assertEquals("pt-br-x-ptd-local", chosen?.name)
    }

    @Test
    fun returnsNullWhenOnlyFemaleVoicesExistSoPitchFallbackApplies() {
        val voices = listOf(
            VoiceCandidate("pt-br-x-afs-local", "pt", "BR", requiresNetwork = false, quality = 400),
            VoiceCandidate("pt-br-x-ptf-local", "pt", "BR", requiresNetwork = false, quality = 400)
        )

        assertNull(MaleVoiceSelector.selectBestMalePtBrVoice(voices))
    }
}
