package net.ryuya_dev.galaxyglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.AbstractMap
import java.util.WeakHashMap

private typealias TestEntry = MutableMap.MutableEntry<String, Int>

class WeakMapSnapshotsTest {
    /** 件数を確認した直後に最後のキーが回収された状態を、実際の GC に頼らず再現する。 */
    private class StaleSizeMap : WeakHashMap<String, Int>() {
        override val size: Int get() = 1
    }

    /** 1 件目を取得した後、2 件目の存在確認と取得の間で走査が中断される。 */
    private class InterruptedMap(private val failure: () -> RuntimeException) : WeakHashMap<String, Int>() {
        override val size: Int get() = error("元のマップの件数は参照できません")

        override val entries: MutableSet<TestEntry> = object : AbstractMutableSet<TestEntry>() {
            override val size: Int get() = error("エントリの件数は参照できません")
            override fun add(element: TestEntry): Boolean = error("追加は不要です")

            override fun iterator(): MutableIterator<TestEntry> = object : MutableIterator<TestEntry> {
                private var position = 0

                override fun hasNext() = position < 2

                override fun next(): TestEntry {
                    if (position++ == 0) return AbstractMap.SimpleEntry("first", 1)
                    throw failure()
                }

                override fun remove(): Unit = error("削除は不要です")
            }
        }
    }

    @Test
    fun liveEntriesVisitEachKeyOnceAndKeepNullValuesButNotNullKeys() {
        val map = WeakHashMap<String?, Int?>()
        map["first"] = 1
        map["second"] = 1
        map["third"] = null
        map[null] = 99
        val visited = mutableMapOf<String?, Int?>()
        map.forEachLiveEntry { key, value ->
            assertFalse(visited.containsKey(key))
            visited[key] = value
        }
        assertEquals(mapOf("first" to 1, "second" to 1, "third" to null), visited)
        assertEquals(4, map.size)
    }

    @Test
    fun liveEntriesIgnoreEmptyMapsEvenWithAStaleSize() {
        for (map in listOf(WeakHashMap<String, Int>(), StaleSizeMap())) {
            map.forEachLiveEntry { _, _ -> error("空のマップに項目はありません") }
        }
    }

    @Test
    fun liveEntriesStopAfterTheLastReadableEntry() {
        for (map in listOf(InterruptedMap { NoSuchElementException() }, InterruptedMap { ConcurrentModificationException() })) {
            val visited = mutableListOf<Pair<String, Int>>()
            map.forEachLiveEntry { key, value -> visited += key to value }
            assertEquals(listOf("first" to 1), visited)
        }
    }

    @Test
    fun liveEntriesPropagateFailuresFromTheReader() {
        val map = WeakHashMap(mapOf("key" to 1))
        assertThrows(NoSuchElementException::class.java) {
            map.forEachLiveEntry { _, _ -> throw NoSuchElementException() }
        }
        assertThrows(ConcurrentModificationException::class.java) {
            map.forEachLiveEntry { _, _ -> throw ConcurrentModificationException() }
        }
    }

    @Test
    fun staleSingleEntrySizeBreaksToListButSnapshotsAreEmpty() {
        val map = StaleSizeMap()
        assertEquals(1, map.size)
        val iterator = map.entries.iterator()
        assertFalse(iterator.hasNext())
        assertThrows(NoSuchElementException::class.java) { iterator.next() }

        assertThrows(NoSuchElementException::class.java) { map.keys.toList() }
        assertThrows(NoSuchElementException::class.java) { map.values.toList() }
        assertThrows(NoSuchElementException::class.java) { map.entries.toList() }
        assertEmptySnapshots(map)
    }

    @Test
    fun missingEntryAfterHasNextPreservesCopiedItems() {
        assertPartialSnapshots(InterruptedMap { NoSuchElementException() })
    }

    @Test
    fun concurrentModificationDuringCopyPreservesCopiedItems() {
        assertPartialSnapshots(InterruptedMap { ConcurrentModificationException() })
    }

    @Test
    fun removingAndClearingOriginalDuringIterationLeavesSnapshotsIntact() {
        val original = mapOf("first" to 1, "second" to 2, "third" to 3)
        val map = WeakHashMap(original)
        val keys = map.snapshotKeys()
        val values = map.snapshotValues()
        val pairs = map.snapshotPairs()
        val visited = mutableMapOf<String, Int>()

        for ((key, value) in pairs) {
            if (visited.isEmpty()) {
                assertEquals(value, map.remove(key))
                map.clear()
            }
            visited[key] = value
        }

        assertTrue(map.isEmpty())
        assertEquals(original, visited)
        assertEquals(original.keys, keys.toSet())
        assertEquals(original.values.sorted(), values.sorted())
        assertEquals(original, pairs.toMap())
    }

    @Test
    fun multipleEntriesPreserveDuplicateValues() {
        val original = mapOf("first" to 1, "second" to 2, "third" to 1)
        val map = WeakHashMap(original)
        assertEquals(original.keys, map.snapshotKeys().toSet())
        assertEquals(listOf(1, 1, 2), map.snapshotValues().sorted())
        assertEquals(original, map.snapshotPairs().toMap())
    }

    @Test
    fun singleEntryPreservesNullValue() {
        val map = WeakHashMap<String, Int?>()
        map["only"] = null
        assertEquals(listOf("only"), map.snapshotKeys())
        assertEquals(listOf(null), map.snapshotValues())
        assertEquals(listOf("only" to null), map.snapshotPairs())
    }

    @Test
    fun nullKeyAndItsValueAreSkipped() {
        val map = WeakHashMap<String?, Int>()
        map[null] = 0
        map["kept"] = 1
        assertEquals(listOf("kept"), map.snapshotKeys())
        assertEquals(listOf(1), map.snapshotValues())
        assertEquals(listOf("kept" to 1), map.snapshotPairs())
    }

    @Test
    fun emptyMapReturnsEmptySnapshots() {
        assertEmptySnapshots(WeakHashMap())
    }

    private fun assertEmptySnapshots(map: WeakHashMap<String, Int>) {
        assertTrue(map.snapshotKeys().isEmpty())
        assertTrue(map.snapshotValues().isEmpty())
        assertTrue(map.snapshotPairs().isEmpty())
    }

    private fun assertPartialSnapshots(map: InterruptedMap) {
        assertEquals(listOf("first"), map.snapshotKeys())
        assertEquals(listOf(1), map.snapshotValues())
        assertEquals(listOf("first" to 1), map.snapshotPairs())
    }
}
