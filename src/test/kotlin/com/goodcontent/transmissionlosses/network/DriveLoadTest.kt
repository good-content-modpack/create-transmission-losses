package com.goodcontent.transmissionlosses.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriveLoadTest {
    private fun line(length: Int, demand: Double = 1024.0, rpm: Float = 32f) =
        DriveLoad.solve(List(length + 2) { i -> DriveLoad.Node(i - 1, 0, rpm,
            if (i == length + 1) demand else 0.0, if (i == 0) 1e9 else 0.0) })

    @Test fun distanceAndSpeed() {
        assertEquals(0.0, line(0).extra)
        var previous = 0.0
        for (length in listOf(16, 64, 256, 1024, 2000)) {
            val load = line(length)
            println("$length shafts: extra=${load.extra}, limited=${load.limited}")
            assertTrue(load.extra > previous)
            assertEquals(2 * load.extra, line(length, 2048.0).extra, 1e-6)
            assertEquals(0.0, line(length, 0.0).extra)
            previous = load.extra
        }
        assertFalse(line(64).limited)
        assertTrue(line(2000, rpm = 1f).limited)
        assertTrue(line(1024, rpm = -256f).limited)
        assertTrue(line(1, 32768.0).limited)
    }

    @Test fun distantSecondaryGeneratorCannotBackfeedForFree() {
        val remote = List(2002) { i -> DriveLoad.Node(i - 1, 0, 32f,
            if (i == 0) 1024.0 else 0.0, if (i == 2001) 1e9 else 0.0) }
        assertTrue(DriveLoad.solve(remote).limited)
        assertEquals(line(2000).extra, DriveLoad.solve(remote).extra, .01)
        val local = remote.toMutableList().apply { set(0, first().copy(supply = 1024.0)) }
        assertEquals(0.0, DriveLoad.solve(local).extra)
    }

    @Test fun branchesAndSpans() {
        val root = DriveLoad.Node(-1, 0, 32f, 0.0)
        val consumer = DriveLoad.Node(0, 16, 32f, 1024.0)
        val trunk = listOf(root, consumer)
        assertEquals(line(16).extra, DriveLoad.solve(trunk).extra, 1e-8)
        assertEquals(DriveLoad.solve(trunk), DriveLoad.solve(trunk + consumer.copy(demand = 0.0, span = 2000)))
        assertEquals(0.0, DriveLoad.solve(listOf(root, consumer.copy(supply = 1024.0))).extra, 1e-8)
        assertEquals(0.0, DriveLoad.solve(listOf(root.copy(parent = 1), consumer)).extra)
        assertEquals(256.0, DriveLoad.solve(listOf(root, consumer.copy(span = 0, rpm = -256f, processing = true))).extra)
        assertEquals(0.0, DriveLoad.solve(listOf(root, consumer.copy(span = 0, rpm = 128f, processing = true))).extra)
    }
}
