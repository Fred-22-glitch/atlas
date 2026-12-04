package com.alfredo.atlas.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtlasModelsTest {

    @Test
    fun sanitizeTitleNormalizesWhitespaceAndEnforcesMaxLength() {
        val longRaw = "   Atualizar   o servidor principal   e revisar todos os backups semanais do laboratório inteiro   "
        val sanitized = Task.sanitizeTitle(longRaw)

        assertTrue(sanitized.length <= Task.MAX_TITLE_LENGTH)
        assertTrue(sanitized.endsWith("…"))
        assertFalse(sanitized.contains("  "))
    }

    @Test
    fun enumParsingAndRoutineStatsBehaveSafely() {
        assertEquals(ContextTag.PC, ContextTag.fromDbValue("PC"))
        assertEquals(ContextTag.ANY, ContextTag.fromDbValue("desconhecido"))
        assertEquals(TaskStatus.INTERRUPTED, TaskStatus.fromDbValue("interrupted"))
        assertEquals(TaskStatus.OPEN, TaskStatus.fromDbValue(null))

        val emptyStats = RoutineWindowStats(acceptedCount = 0, ignoredCount = 0)
        assertEquals(0, emptyStats.totalSamples)
        assertEquals(1.0, emptyStats.acceptanceRate, 0.0001)

        val sampledStats = RoutineWindowStats(acceptedCount = 1, ignoredCount = 4)
        assertEquals(5, sampledStats.totalSamples)
        assertEquals(0.20, sampledStats.acceptanceRate, 0.0001)
    }

    @Test
    fun clampUrgencyKeepsValuesWithinValidRange() {
        assertEquals(1, Task.clampUrgency(0))
        assertEquals(2, Task.clampUrgency(2))
        assertEquals(3, Task.clampUrgency(9))
    }
}
