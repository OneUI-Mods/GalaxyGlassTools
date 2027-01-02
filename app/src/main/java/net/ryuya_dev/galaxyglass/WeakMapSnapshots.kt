package net.ryuya_dev.galaxyglass

import java.util.WeakHashMap

/** 取得できた非 null のキーを強参照で保持する。 */
internal fun <K, V> WeakHashMap<K, V>.snapshotKeys(): List<K> =
    snapshotEntries { key, _ -> key }

/** キーが残っている項目の値を、重複も含めて保持する。 */
internal fun <K, V> WeakHashMap<K, V>.snapshotValues(): List<V> =
    snapshotEntries { _, value -> value }

/** 元のマップから独立したキーと値の組を返し、走査中の削除や全消去を可能にする。 */
internal fun <K, V> WeakHashMap<K, V>.snapshotPairs(): List<Pair<K, V>> =
    snapshotEntries { key, value -> key to value }

/**
 * toList() は要素数が 1 のとき、hasNext() を確認せずに next() を呼ぶ。
 * 件数の取得直後にも弱参照のキーは回収され得るため、entries.iterator() で
 * 取得できる項目だけを一度走査し、元のマップのエントリを持ち出さずにコピーする。
 */
private inline fun <K, V, R> WeakHashMap<K, V>.snapshotEntries(transform: (K, V) -> R): List<R> {
    val snapshot = ArrayList<R>()
    forEachLiveEntry { key, value -> snapshot.add(transform(key, value)) }
    return snapshot
}

/** 読み取り専用。キーが残っている項目だけを渡す。走査中にマップを変更する場合はコピーを使う。 */
internal inline fun <K, V> WeakHashMap<K, V>.forEachLiveEntry(action: (K, V) -> Unit) {
    val iterator = try {
        entries.iterator()
    } catch (_: NoSuchElementException) {
        return
    } catch (_: ConcurrentModificationException) {
        return
    }
    while (true) {
        val key: K
        val value: V
        try {
            if (!iterator.hasNext()) return
            val entry = iterator.next()
            key = entry.key ?: continue
            value = entry.value
        } catch (_: NoSuchElementException) {
            // 存在確認の直後に回収済みの項目が除去される場合がある。
            return
        } catch (_: ConcurrentModificationException) {
            // 変更によって無効になったイテレータは再利用しない。
            return
        }
        // 呼び出し元の例外は走査の中断と区別する。
        action(key, value)
    }
}
