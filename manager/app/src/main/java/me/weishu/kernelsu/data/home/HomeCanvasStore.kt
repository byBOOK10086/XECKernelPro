package me.weishu.kernelsu.data.home

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.core.editAndCommit
import org.json.JSONArray
import org.json.JSONObject

enum class HomeCanvasWidgetType(val key: String) {
    STATUS("status"), STATS("stats"), DEVICE("device"), SECURITY("security"), MODULES("modules"), SUPPORT("support"),
}

data class HomeCanvasAppearance(
    val backgroundArgb: Long? = null,
    val borderArgb: Long? = null,
    val borderDp: Int = 0,
    val cornerDp: Int = 16,
    val paddingDp: Int = 16,
    /** 占据的列数：1 = 半宽（仅双列画布有效），2 = 整行。 */
    val span: Int = 2,
    /** 最小高度（dp）：0 = 跟随内容。 */
    val minHeightDp: Int = 0,
)

data class HomeCanvasWidget(
    val id: String,
    val type: HomeCanvasWidgetType,
    val appearance: HomeCanvasAppearance = HomeCanvasAppearance(),
)

data class HomeCanvasDraft(
    val schemaVersion: Int = 1,
    val widgets: List<HomeCanvasWidget> = emptyList(),
    val spacingDp: Int = 12,
    val horizontalPaddingDp: Int = 16,
    /** 画布列数：1 = 单列（默认，与旧版一致），2 = 双列网格。 */
    val columns: Int = 1,
)

object HomeCanvasCodec {
    fun normalize(draft: HomeCanvasDraft): HomeCanvasDraft {
        val columns = draft.columns.coerceIn(1, 2)
        return draft.copy(
            widgets = draft.widgets.distinctBy { it.type }.map { widget ->
                val style = widget.appearance
                widget.copy(id = widget.type.key, appearance = style.copy(
                    backgroundArgb = style.backgroundArgb?.takeIf { it in 0..0xffffffffL },
                    borderArgb = style.borderArgb?.takeIf { it in 0..0xffffffffL },
                    borderDp = style.borderDp.coerceIn(0, 4),
                    cornerDp = style.cornerDp.coerceIn(0, 36),
                    paddingDp = style.paddingDp.coerceIn(8, 24),
                    // 单列画布里"半宽"没有意义，一律拉回整行。
                    span = if (columns == 1) 2 else style.span.coerceIn(1, 2),
                    minHeightDp = style.minHeightDp.coerceIn(0, 240),
                ))
            },
            spacingDp = draft.spacingDp.coerceIn(4, 24),
            horizontalPaddingDp = draft.horizontalPaddingDp.coerceIn(8, 28),
            columns = columns,
        )
    }

    fun encode(draft: HomeCanvasDraft): String {
        val clean = normalize(draft)
        val widgets = JSONArray()
        clean.widgets.forEach { widget ->
            val style = widget.appearance
            widgets.put(JSONObject().apply {
                put("type", widget.type.key)
                put("background", style.backgroundArgb)
                put("border", style.borderArgb)
                put("borderDp", style.borderDp)
                put("cornerDp", style.cornerDp)
                put("paddingDp", style.paddingDp)
                put("span", style.span)
                put("minHeightDp", style.minHeightDp)
            })
        }
        return JSONObject().apply {
            put("version", clean.schemaVersion)
            put("widgets", widgets)
            put("spacingDp", clean.spacingDp)
            put("horizontalPaddingDp", clean.horizontalPaddingDp)
            put("columns", clean.columns)
        }.toString()
    }

    fun decode(raw: String): HomeCanvasDraft? {
        if (raw.length > 8192) return null
        return runCatching {
            val json = JSONObject(raw)
            if (json.optInt("version") != 1) return null
            val entries = json.getJSONArray("widgets")
            val widgets = buildList {
                for (i in 0 until entries.length()) {
                    val card = entries.optJSONObject(i) ?: continue
                    val type = HomeCanvasWidgetType.entries.firstOrNull { it.key == card.optString("type") } ?: continue
                    add(HomeCanvasWidget(type.key, type, HomeCanvasAppearance(
                        backgroundArgb = card.optLong("background", -1).takeIf { it >= 0 },
                        borderArgb = card.optLong("border", -1).takeIf { it >= 0 },
                        borderDp = card.optInt("borderDp", 0),
                        cornerDp = card.optInt("cornerDp", 16),
                        paddingDp = card.optInt("paddingDp", 16),
                        span = card.optInt("span", 2),
                        minHeightDp = card.optInt("minHeightDp", 0),
                    )))
                }
            }
            normalize(HomeCanvasDraft(widgets = widgets,
                spacingDp = json.optInt("spacingDp", 12),
                horizontalPaddingDp = json.optInt("horizontalPaddingDp", 16),
                columns = json.optInt("columns", 1)))
        }.getOrNull()
    }
}

object HomeCanvasStore {
    private const val PREFS = "home_canvas"
    private const val ENABLED = "enabled"
    private const val SAVED = "saved"
    private val mutex = Mutex()
    private var active: MutableStateFlow<HomeCanvasDraft?>? = null

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lastSaved(context: Context): HomeCanvasDraft? = prefs(context).getString(SAVED, null)
        ?.let(HomeCanvasCodec::decode)?.takeIf { it.widgets.isNotEmpty() }

    fun read(context: Context): HomeCanvasDraft? =
        if (prefs(context).getBoolean(ENABLED, false)) lastSaved(context) else null

    @Synchronized
    fun state(context: Context): StateFlow<HomeCanvasDraft?> = mutableState(context)

    @Synchronized
    private fun mutableState(context: Context): MutableStateFlow<HomeCanvasDraft?> =
        active ?: MutableStateFlow(read(context)).also { active = it }

    fun normalize(draft: HomeCanvasDraft) = HomeCanvasCodec.normalize(draft)

    suspend fun save(context: Context, draft: HomeCanvasDraft): Boolean = apply(context, draft)

    suspend fun apply(context: Context, draft: HomeCanvasDraft): Boolean = withContext(Dispatchers.IO) {
        val clean = normalize(draft)
        if (clean.schemaVersion != 1 || clean.widgets.isEmpty()) return@withContext false
        mutex.withLock {
            val state = mutableState(context)
            val previous = prefs(context).all
            val success = prefs(context).editAndCommit {
                putString(SAVED, HomeCanvasCodec.encode(clean))
                putBoolean(ENABLED, true)
            }
            if (success) state.value = clean else restorePreferences(context, previous)
            success
        }
    }

    suspend fun restoreDefault(context: Context): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = mutableState(context)
            val previous = prefs(context).all
            val success = prefs(context).editAndCommit { putBoolean(ENABLED, false) }
            if (success) state.value = null else restorePreferences(context, previous)
            success
        }
    }

    private fun restorePreferences(context: Context, previous: Map<String, *>) {
        val saved = previous[SAVED] as? String
        prefs(context).editAndCommit {
            putString(SAVED, saved)
            putBoolean(ENABLED, previous[ENABLED] == true)
        }
    }
}
