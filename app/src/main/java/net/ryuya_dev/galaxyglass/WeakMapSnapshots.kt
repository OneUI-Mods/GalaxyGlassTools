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
    try {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val key = entry.key ?: continue
            val value = entry.value
            snapshot.add(transform(key, value))
        }
    } catch (_: NoSuchElementException) {
        // hasNext() の直後に回収済みの項目が除去されて next() が失敗しても、取得済みの分は返す。
    } catch (_: ConcurrentModificationException) {
        // コピー中に元のマップが変更された場合も、無効になったイテレータは再利用しない。
    }
    return snapshot
}
