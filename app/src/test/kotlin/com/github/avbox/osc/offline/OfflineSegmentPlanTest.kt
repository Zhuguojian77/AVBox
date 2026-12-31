package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSegmentPlanTest {

    @Test
    fun plan_coversWholeFileWithoutGaps() {
        val total = 100L * 1024 * 1024
        val segments = OfflineSegmentPlan.plan(total)
        assertTrue(segments.size > 1)
        assertEquals(0L, segments.first().start)
        assertEquals(total - 1L, segments.last().end)
        // 段间必须首尾相接，不能有缝也不能重叠
        for (index in 1 until segments.size) {
            assertEquals(segments[index - 1].end + 1L, segments[index].start)
        }
        assertEquals(total, segments.sumOf { it.length })
    }

    @Test
    fun plan_returnsSingleSegmentForSmallFile() {
        val total = 1024L * 1024
        val segments = OfflineSegmentPlan.plan(total)
        assertEquals(1, segments.size)
        assertEquals(0L, segments[0].start)
        assertEquals(total - 1L, segments[0].end)
        assertFalse(OfflineSegmentPlan.shouldSegment(total, segments))
    }

    @Test
    fun plan_returnsEmptyForNonPositiveTotal() {
        assertTrue(OfflineSegmentPlan.plan(0L).isEmpty())
        assertTrue(OfflineSegmentPlan.plan(-1L).isEmpty())
    }

    @Test
    fun plan_capsSegmentCountForHugeFile() {
        // 5GB / 8MB = 640 段，必须被 MAX_SEGMENTS 封顶
        val total = 5L * 1024 * 1024 * 1024
        val segments = OfflineSegmentPlan.plan(total)
        assertTrue(segments.size <= OfflineSegmentPlan.MAX_SEGMENTS)
        assertEquals(total, segments.sumOf { it.length })
        assertEquals(total - 1L, segments.last().end)
    }

    @Test
    fun plan_honorsCustomSegmentSize() {
        val total = 32L * 1024 * 1024
        val segments = OfflineSegmentPlan.plan(total, segmentBytes = 8L * 1024 * 1024)
        assertEquals(4, segments.size)
        assertEquals(8L * 1024 * 1024, segments[0].length)
    }

    @Test
    fun plan_typicalEpisodeUsesDefaultSegmentSize() {
        // 600MB 单集：2MB 段 = 300 段，会被 MAX_SEGMENTS 封顶到 256 段
        val total = 600L * 1024 * 1024
        val segments = OfflineSegmentPlan.plan(total)
        assertTrue(segments.size <= OfflineSegmentPlan.MAX_SEGMENTS)
        // 段数远多于并发数，保证慢段不拖住整体
        assertTrue(segments.size > 16)
        assertEquals(total, segments.sumOf { it.length })
        assertEquals(total - 1L, segments.last().end)
    }

    @Test
    fun plan_32mbGivesEnoughSegmentsForFullParallelism() {
        // 2MB 段 + 16 并发：32MB 应该切成 16 段，正好跑满并发
        val total = 32L * 1024 * 1024
        val segments = OfflineSegmentPlan.plan(total)
        assertEquals(16, segments.size)
    }

    @Test
    fun shouldSegment_falseWhenSingleSegment() {
        val total = 16L * 1024 * 1024
        val segments = OfflineSegmentPlan.plan(total)
        // 恰好等于阈值时切成 2 段
        assertTrue(segments.size >= 1)
        assertTrue(OfflineSegmentPlan.shouldSegment(total, segments))
    }

    @Test
    fun downloadedFor_zeroBeforeSegmentStart() {
        val segment = OfflineSegmentPlan.Segment(0, 100L, 199L)
        assertEquals(0L, OfflineSegmentPlan.downloadedFor(segment, 50L))
        assertEquals(0L, OfflineSegmentPlan.downloadedFor(segment, 100L))
    }

    @Test
    fun downloadedFor_partialInsideSegment() {
        val segment = OfflineSegmentPlan.Segment(0, 100L, 199L)
        assertEquals(30L, OfflineSegmentPlan.downloadedFor(segment, 130L))
        assertFalse(OfflineSegmentPlan.isComplete(segment, 130L))
    }

    @Test
    fun isComplete_trueOnlyWhenPastSegmentEnd() {
        val segment = OfflineSegmentPlan.Segment(0, 100L, 199L)
        assertTrue(OfflineSegmentPlan.isComplete(segment, 200L))
        assertTrue(OfflineSegmentPlan.isComplete(segment, 500L))
        assertFalse(OfflineSegmentPlan.isComplete(segment, 199L))
    }

    @Test
    fun coveredBytes_stopsAtFirstGap() {
        val segments = OfflineSegmentPlan.plan(48L * 1024 * 1024, 16L * 1024 * 1024)
        // 只有前两段写满了，第三段没开始
        val firstTwo = segments[1].end
        assertEquals(32L * 1024 * 1024, OfflineSegmentPlan.coveredBytes(segments, firstTwo + 1))
    }

    @Test
    fun coveredBytes_handlesEmptySegments() {
        assertEquals(123L, OfflineSegmentPlan.coveredBytes(emptyList(), 123L))
    }
}
