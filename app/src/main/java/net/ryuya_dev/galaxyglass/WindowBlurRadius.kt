package net.ryuya_dev.galaxyglass

import java.lang.reflect.Field
import java.lang.reflect.Modifier

/** 実装クラスごとにぼかし半径の宣言元を調べ、取得できない場合も記録する。 */
internal object WindowBlurRadius {
    private val fields = mutableMapOf<Class<*>, Field?>()

    @Synchronized
    fun field(type: Class<*>): Field? {
        if (fields.containsKey(type)) return fields[type]
        val found = generateSequence(type) { it.superclass }.firstNotNullOfOrNull { owner ->
            try {
                owner.getDeclaredField("mBackgroundBlurRadius").takeIf {
                    it.type == Int::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
                }?.apply { isAccessible = true }
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
        }
        fields[type] = found
        return found
    }
}
