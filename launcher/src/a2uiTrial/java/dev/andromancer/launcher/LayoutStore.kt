package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** Keep the exact value read for compare-and-set, even if a future version cannot parse it. */
internal class SavedLayout private constructor(
    val source: SavedDesign, val code: String?, val plan: LayoutPlan?,
) {
    val unreadable get() = code != null && plan == null

    companion object {
        fun decode(source: SavedDesign, code: String?): SavedLayout {
            val plan = try {
                code?.let { LayoutPlan.parse(LayoutKind.forApp(source.definition), it).checkFor(source.definition) }
            } catch (_: IllegalArgumentException) { null }
            return SavedLayout(source, code, plan)
        }
    }
}

// The optional table is created only on the first approved layout. A new design revision
// starts with its own defaults. Deleting the parent through the existing review covers layouts.
private fun SQLiteDatabase.layoutCode(source: SavedDesign): String? {
    val exists = rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='app_layouts'", null)
        .use { it.moveToFirst() }
    if (!exists) return null
    return rawQuery("SELECT code FROM app_layouts WHERE app_id = ? AND revision = ?",
        arrayOf(source.id.toString(), source.revision.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
}

internal fun AppStore.readLayout(source: SavedDesign) = forDesign(source, false) {
    SavedLayout.decode(source, layoutCode(source))
}

internal fun AppStore.saveLayout(before: SavedLayout, plan: LayoutPlan?): SavedLayout =
    forDesign(before.source, true) { writeLayout(before, plan) }

/** Both writes must succeed, including the layout compatibility check, or neither is committed. */
internal fun AppStore.createWithLayout(design: Definition, plan: LayoutPlan): SavedApp =
    createConfigured(design) { source -> writeLayout(SavedLayout.decode(source, null), plan) }

private fun SQLiteDatabase.writeLayout(before: SavedLayout, plan: LayoutPlan?): SavedLayout {
    val source = before.source
    val checked = SavedLayout.decode(source, plan?.code)
    require(!checked.unreadable && (plan == null || plan.kind == checked.plan?.kind)) { LAYOUT_INVALID }
    require(layoutCode(source) == before.code) { "The layout changed. Reopen the app." }
    if (checked.code == before.code) return checked
    execSQL("""CREATE TABLE IF NOT EXISTS app_layouts (
        app_id INTEGER NOT NULL,
        revision INTEGER NOT NULL,
        code TEXT CHECK (length(code) BETWEEN 1 AND 96),
        PRIMARY KEY (app_id, revision),
        FOREIGN KEY (app_id, revision) REFERENCES revisions(app_id, revision) ON DELETE CASCADE
    )""")
    val values = ContentValues().apply { put("code", checked.code) }
    val where = arrayOf(source.id.toString(), source.revision.toString())
    if (update("app_layouts", values, "app_id = ? AND revision = ?", where) == 0) {
        values.put("app_id", source.id)
        values.put("revision", source.revision)
        insertOrThrow("app_layouts", null, values)
    }
    return checked
}
