package com.scheda.app.file

import com.google.gson.Gson
import com.google.gson.stream.JsonReader
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializableLayer
import com.scheda.app.model.SerializablePrimitive
import com.scheda.app.model.SerializableUndoHistory
import com.scheda.app.model.SerializableUndoSnapshot
import com.scheda.app.model.SerializableUndoSnapshotRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.StringReader

/** 打开 JSON 跳读 undo 大字段、后台只读 undo 字段的纯逻辑测试。 */
class DocumentJsonParserTest {

    private val gson = Gson()

    private fun bodyDoc(): SchedaDocument = SchedaDocument(
        version = 6,
        name = "测试图纸",
        primitives = listOf(
            SerializablePrimitive(
                type = "line",
                color = 0xFF112233.toInt(),
                strokeWidth = 5f,
                startX = 1f, startY = 2f, endX = 30f, endY = 40f,
                layerId = 2,
                lineType = "DASHED",
                dashLength = 15f,
                gapLength = 6f,
                lineScaleFactor = 1.5f
            )
        ),
        layers = listOf(
            SerializableLayer(0, "图层0"),
            SerializableLayer(2, "标注层", 0xFF00AAFF.toInt(), isVisible = true, isLocked = true)
        ),
        blockDefs = emptyList(),
        activeLayerId = 2,
        canvasOffsetX = -12.5f,
        canvasOffsetY = 34.5f,
        canvasScale = 2.25f,
        numberHorizontal = false,
        rangeReversed = true,
        strokeWidth = 7.5f,
        globalLineScale = 1.75f,
        numberStart = 10,
        rangeStart = 11,
        rangeEnd = 22,
        rangeLastEnd = 21
    )

    private fun parseOpen(json: String): SchedaDocument? =
        DocumentJsonParser.parseDocument(gson, JsonReader(StringReader(json)))

    private fun parseHistory(json: String): UndoHistoryData? =
        DocumentJsonParser.parseUndoHistory(gson, JsonReader(StringReader(json)))

    @Test
    fun openParseSkipsBothUndoFieldsAndKeepsBody() {
        val clean = bodyDoc()
        val v2 = SerializableUndoHistory(
            snapshots = listOf(
                SerializableUndoSnapshotRef(
                    primitiveRefs = emptyList(),
                    activeLayerId = 9,
                    canvasOffsetX = 1f,
                    canvasOffsetY = 2f,
                    canvasScale = 3f
                )
            ),
            imageData = mapOf("deleted-image" to "A".repeat(10_000))
        )
        val legacy = listOf(
            SerializableUndoSnapshot(
                activeLayerId = 8,
                canvasOffsetX = 5f,
                canvasScale = 0.5f
            )
        )
        val json = gson.toJson(clean.copy(undoHistory = legacy, undoHistoryV2 = v2))
        assertNotNull(json)

        val opened = parseOpen(json)
        assertNotNull(opened)
        assertEquals(clean, opened)
        assertNull(opened!!.undoHistory)
        assertNull(opened.undoHistoryV2)

        val history = parseHistory(json)
        assertNotNull(history)
        assertEquals(legacy, history!!.undoHistory)
        assertEquals(v2, history.undoHistoryV2)
    }

    @Test
    fun historyParseReadsLegacyOnlyAndV2Only() {
        val clean = bodyDoc()
        val legacy = listOf(SerializableUndoSnapshot(activeLayerId = 8, canvasOffsetX = 5f))
        val legacyJson = gson.toJson(clean.copy(undoHistory = legacy, undoHistoryV2 = null))
        val onlyLegacy = parseHistory(legacyJson)
        assertNotNull(onlyLegacy)
        assertEquals(legacy, onlyLegacy!!.undoHistory)
        assertNull(onlyLegacy.undoHistoryV2)
        assertNull(parseOpen(legacyJson)!!.undoHistory)

        val v2 = SerializableUndoHistory(
            primitivePool = emptyList(),
            layerPool = emptyList(),
            blockDefPool = emptyList(),
            imagePool = emptyList(),
            snapshots = listOf(SerializableUndoSnapshotRef(activeLayerId = 7)),
            imageData = null
        )
        val v2Json = gson.toJson(clean.copy(undoHistory = null, undoHistoryV2 = v2))
        val onlyV2 = parseHistory(v2Json)
        assertNotNull(onlyV2)
        assertNull(onlyV2!!.undoHistory)
        assertEquals(v2, onlyV2.undoHistoryV2)
    }

    @Test
    fun openParseSkipsUndoContentWithoutTypingItAndHistoryParseFailsSoftly() {
        val clean = bodyDoc()
        val cleanJson = gson.toJson(clean.copy(undoHistory = null, undoHistoryV2 = null))
        // 结构合法但类型完全不对的 undo 字段：打开跳读不应因此报错（证明没有绑定该字段）
        val injected = cleanJson.trimEnd().removeSuffix("}") +
            ",\"undoHistory\":\"not-a-list\",\"undoHistoryV2\":\"not-an-object\"}"
        val opened = parseOpen(injected)
        assertNotNull(opened)
        assertEquals(clean, opened)

        // 补读遇到同一份坏字段时抛错（上层 StorageManager 捕获后按无历史处理）
        val historyResult = runCatching { parseHistory(injected) }
        assertNotNull(historyResult)
        assertEquals(true, historyResult.isFailure || historyResult.getOrNull() == null)
    }

    @Test
    fun missingOrNullHistoryReturnsNull() {
        val cleanJson = gson.toJson(bodyDoc().copy(undoHistory = null, undoHistoryV2 = null))
        assertNull(parseHistory(cleanJson))
        val nullFields = cleanJson.trimEnd().removeSuffix("}") +
            ",\"undoHistory\":null,\"undoHistoryV2\":null}"
        assertNull(parseHistory(nullFields))
        assertNotNull(parseOpen(nullFields))
        assertNull(parseOpen("null"))
        assertNull(parseHistory("null"))
    }

    @Test
    fun arcPrimitiveSurvivesBodyAndUndoHistoryParseWithVersionSeven() {
        // 含 arc 的文档（主体 + 撤销池）在打开跳读路径和后台历史补读路径下都保持字段；
        // version 7 仅信息字段不参与解析，未知的未来字段被忽略。
        val arc = SerializablePrimitive(
            type = "arc",
            color = 0xFF123456.toInt(),
            strokeWidth = 3f,
            centerX = 10f, centerY = 20f,
            rotation = 0.4f,
            circleRx = 30f, circleRy = 15f,
            startAngle = 0.5f, sweepAngle = -1.25f,
            layerId = 4,
            lineType = "DASHED",
            dashLength = 15f,
            gapLength = 6f,
            lineScaleFactor = 1.25f
        )
        val clean = bodyDoc().copy(version = 7, primitives = listOf(arc))
        val history = SerializableUndoHistory(
            primitivePool = listOf(arc),
            snapshots = listOf(SerializableUndoSnapshotRef(primitiveRefs = listOf(0)))
        )
        val json = gson.toJson(clean.copy(undoHistoryV2 = history))
        // 未知字段（未来版本新增）应被 Gson 忽略
        val withUnknownField = json.trimEnd().removeSuffix("}") + ",\"futureField\":{\"a\":1}}"

        val opened = parseOpen(withUnknownField)
        assertNotNull(opened)
        assertEquals(clean, opened)
        assertEquals(7, opened!!.version)
        assertEquals(arc, opened.primitives.single())

        val parsedHistory = parseHistory(withUnknownField)
        assertNotNull(parsedHistory)
        assertEquals(listOf(arc), parsedHistory!!.undoHistoryV2?.primitivePool)
        assertNull(parsedHistory.undoHistory)
    }
}
