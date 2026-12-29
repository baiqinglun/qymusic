package com.qymusic.player.s3

data class ByteSpan(
    val start: Long,
    val length: Long,
) {
    val endExclusive: Long
        get() = if (length <= 0L) start else if (length > Long.MAX_VALUE - start) Long.MAX_VALUE else start + length
}

/**
 * 边听边下字节区间规划器（纯 JVM，无 Android 依赖）：
 * 给定文件总字节数与 SimpleCache 中已有分片集合，精确算出尚未覆盖的字节空洞，
 * 避免与播放器已拉取或 Seek 跳转后已缓存的区间发生重复网络请求。
 */
object S3GapPlanner {

    /** 合并重叠/相邻的合法分片并裁剪到 [0, totalBytes)。 */
    fun mergeSpans(totalBytes: Long, spans: List<ByteSpan>): List<ByteSpan> {
        if (totalBytes <= 0L || spans.isEmpty()) return emptyList()
        val normalized = spans
            .mapNotNull { span ->
                if (span.length <= 0L) return@mapNotNull null
                val start = span.start.coerceAtLeast(0L)
                val end = span.endExclusive.coerceAtMost(totalBytes)
                if (end <= start) null else ByteSpan(start, end - start)
            }
            .sortedBy { it.start }
        if (normalized.isEmpty()) return emptyList()

        val merged = mutableListOf<ByteSpan>()
        var curStart = normalized[0].start
        var curEnd = normalized[0].endExclusive
        for (i in 1 until normalized.size) {
            val next = normalized[i]
            if (next.start <= curEnd) {
                curEnd = maxOf(curEnd, next.endExclusive)
            } else {
                merged += ByteSpan(curStart, curEnd - curStart)
                curStart = next.start
                curEnd = next.endExclusive
            }
        }
        merged += ByteSpan(curStart, curEnd - curStart)
        return merged
    }

    /** 计算 `[0, totalBytes)` 中所有未被缓存覆盖的闭区间 `[start..endInclusive]`。 */
    fun missingGaps(totalBytes: Long, cachedSpans: List<ByteSpan>): List<LongRange> {
        if (totalBytes <= 0L) return emptyList()
        val merged = mergeSpans(totalBytes, cachedSpans)
        if (merged.isEmpty()) return listOf(0L until totalBytes)

        val gaps = mutableListOf<LongRange>()
        var cursor = 0L
        for (span in merged) {
            if (span.start > cursor) {
                gaps += cursor..(span.start - 1L)
            }
            cursor = maxOf(cursor, span.endExclusive)
        }
        if (cursor < totalBytes) {
            gaps += cursor..(totalBytes - 1L)
        }
        return gaps
    }

    /** 将缺失空洞切分为不超过 [chunkSizeBytes] 的 Range 请求块。 */
    fun chunkGaps(
        gaps: List<LongRange>,
        chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
    ): List<LongRange> {
        val step = chunkSizeBytes.coerceAtLeast(1L)
        val chunks = mutableListOf<LongRange>()
        for (gap in gaps) {
            var pos = gap.first
            while (pos <= gap.last) {
                val end = minOf(gap.last, pos + step - 1L)
                chunks += pos..end
                pos = end + 1L
            }
        }
        return chunks
    }

    fun isComplete(totalBytes: Long, cachedSpans: List<ByteSpan>): Boolean {
        if (totalBytes <= 0L) return false
        val merged = mergeSpans(totalBytes, cachedSpans)
        return merged.size == 1 && merged[0].start == 0L && merged[0].endExclusive >= totalBytes
    }

    fun cachedBytesCount(totalBytes: Long, cachedSpans: List<ByteSpan>): Long =
        mergeSpans(totalBytes, cachedSpans).sumOf { it.length }

    const val DEFAULT_CHUNK_SIZE_BYTES = 512L * 1024L
}
