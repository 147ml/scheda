package com.scheda.app.file

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.reflect.TypeToken
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializableUndoHistory
import com.scheda.app.model.SerializableUndoSnapshot

/** 从 .scheda 里只读出的两个撤销历史字段。 */
data class UndoHistoryData(
    val undoHistory: List<SerializableUndoSnapshot>? = null,
    val undoHistoryV2: SerializableUndoHistory? = null
)

/** 后台补读结果：区分“文件里确实没有历史”和“读取/解析失败”，失败不应被当成空历史缓存下来。 */
sealed class UndoHistoryLoadResult {
    data class Loaded(val data: UndoHistoryData?) : UndoHistoryLoadResult()
    data class Failed(val message: String? = null) : UndoHistoryLoadResult()
}

/**
 * .scheda JSON 的按需解析：
 * - [parseDocument]：打开时跳过 undoHistory / undoHistoryV2（JsonReader.skipValue），不绑定这两个大字段；
 * - [parseUndoHistory]：后台补读时只绑定这两个字段，其余字段全部 skipValue。
 *
 * 文件格式不变，仍由 Gson 按任意字段顺序读取。
 */
object DocumentJsonParser {
    private const val FIELD_UNDO_HISTORY = "undoHistory"
    private const val FIELD_UNDO_HISTORY_V2 = "undoHistoryV2"

    fun parseDocument(gson: Gson, reader: JsonReader): SchedaDocument? {
        reader.isLenient = true
        when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                return null
            }
            JsonToken.BEGIN_OBJECT -> Unit
            else -> {
                reader.skipValue()
                return null
            }
        }
        val filtered = JsonObject()
        val elementAdapter = gson.getAdapter(JsonElement::class.java)
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name == FIELD_UNDO_HISTORY || name == FIELD_UNDO_HISTORY_V2) {
                reader.skipValue()
            } else {
                val value = elementAdapter.read(reader) ?: JsonNull.INSTANCE
                filtered.add(name, value)
            }
        }
        reader.endObject()
        val doc = gson.fromJson(filtered, SchedaDocument::class.java) ?: return null
        // 防御：即使文件里字段以其他大小写/重复键形式出现，打开路径也不携带历史。
        return doc.copy(undoHistory = null, undoHistoryV2 = null)
    }

    fun parseUndoHistory(gson: Gson, reader: JsonReader): UndoHistoryData? {
        reader.isLenient = true
        when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                return null
            }
            JsonToken.BEGIN_OBJECT -> Unit
            else -> {
                reader.skipValue()
                return null
            }
        }
        val legacyToken = object : TypeToken<List<SerializableUndoSnapshot>>() {}
        val legacyAdapter = gson.getAdapter(legacyToken)
        val v2Adapter = gson.getAdapter(SerializableUndoHistory::class.java)
        var legacy: List<SerializableUndoSnapshot>? = null
        var v2: SerializableUndoHistory? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                FIELD_UNDO_HISTORY -> {
                    if (reader.peek() == JsonToken.NULL) reader.nextNull()
                    else legacy = legacyAdapter.read(reader)
                }
                FIELD_UNDO_HISTORY_V2 -> {
                    if (reader.peek() == JsonToken.NULL) reader.nextNull()
                    else v2 = v2Adapter.read(reader)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (legacy == null && v2 == null) return null
        return UndoHistoryData(legacy, v2)
    }
}
