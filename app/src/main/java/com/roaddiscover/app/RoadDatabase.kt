package com.roaddiscover.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlin.math.ceil

/** Local SQLite store of downloaded roads and which pieces you have driven. All calls run off the UI thread. */
class RoadDatabase(context: Context) : SQLiteOpenHelper(context, "roads.db", null, 1) {

    companion object {
        /** Long roads are split into pieces of at most this length so they light up gradually. */
        const val MAX_SEGMENT_M = 30.0
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE cells(id INTEGER PRIMARY KEY, fetched_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE ways(id INTEGER PRIMARY KEY, highway TEXT, name TEXT)")
        db.execSQL(
            "CREATE TABLE segments(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, way_id INTEGER NOT NULL, cell INTEGER NOT NULL, " +
                "cls INTEGER NOT NULL, lat1 REAL NOT NULL, lon1 REAL NOT NULL, lat2 REAL NOT NULL, lon2 REAL NOT NULL, " +
                "len REAL NOT NULL, driven INTEGER NOT NULL DEFAULT 0, driven_at INTEGER)"
        )
        db.execSQL("CREATE INDEX idx_segments_cell ON segments(cell)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun fetchedCells(): HashSet<Long> {
        val out = HashSet<Long>()
        readableDatabase.rawQuery("SELECT id FROM cells", null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        return out
    }

    fun loadCell(cell: Long): List<Segment> {
        val out = ArrayList<Segment>()
        readableDatabase.rawQuery(
            "SELECT id, cls, lat1, lon1, lat2, lon2, len, driven FROM segments WHERE cell = ?",
            arrayOf(cell.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Segment(
                        id = c.getLong(0), cls = c.getInt(1),
                        lat1 = c.getDouble(2), lon1 = c.getDouble(3),
                        lat2 = c.getDouble(4), lon2 = c.getDouble(5),
                        length = c.getDouble(6), driven = c.getInt(7) != 0,
                    )
                )
            }
        }
        return out
    }

    /**
     * Stores a downloaded cell. Ways already stored (they cross cell borders) are skipped.
     * Returns the set of cells that received new segments.
     */
    fun insertCell(cell: Long, ways: List<OsmWay>): Set<Long> {
        val touched = HashSet<Long>()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict("cells", null, ContentValues().apply {
                put("id", cell); put("fetched_at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)

            val segStmt = db.compileStatement(
                "INSERT INTO segments(way_id, cell, cls, lat1, lon1, lat2, lon2, len) VALUES (?,?,?,?,?,?,?,?)"
            )
            for (way in ways) {
                val rowId = db.insertWithOnConflict("ways", null, ContentValues().apply {
                    put("id", way.id); put("highway", way.highway); put("name", way.name)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                if (rowId == -1L) continue // already have this road

                val cls = Overpass.roadClass(way.highway)
                for (i in 0 until way.lats.size - 1) {
                    val aLat = way.lats[i]; val aLon = way.lons[i]
                    val bLat = way.lats[i + 1]; val bLon = way.lons[i + 1]
                    val d = Geo.distance(aLat, aLon, bLat, bLon)
                    if (d < 0.5) continue
                    val pieces = ceil(d / MAX_SEGMENT_M).toInt().coerceAtLeast(1)
                    for (k in 0 until pieces) {
                        val t0 = k.toDouble() / pieces
                        val t1 = (k + 1).toDouble() / pieces
                        val lat1 = aLat + (bLat - aLat) * t0
                        val lon1 = aLon + (bLon - aLon) * t0
                        val lat2 = aLat + (bLat - aLat) * t1
                        val lon2 = aLon + (bLon - aLon) * t1
                        val segCell = Cells.keyFor((lat1 + lat2) / 2, (lon1 + lon2) / 2)
                        touched.add(segCell)
                        segStmt.clearBindings()
                        segStmt.bindLong(1, way.id)
                        segStmt.bindLong(2, segCell)
                        segStmt.bindLong(3, cls.toLong())
                        segStmt.bindDouble(4, lat1)
                        segStmt.bindDouble(5, lon1)
                        segStmt.bindDouble(6, lat2)
                        segStmt.bindDouble(7, lon2)
                        segStmt.bindDouble(8, d / pieces)
                        segStmt.executeInsert()
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return touched
    }

    fun markDriven(ids: List<Long>, time: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val stmt = db.compileStatement("UPDATE segments SET driven = 1, driven_at = ? WHERE id = ?")
            for (id in ids) {
                stmt.clearBindings()
                stmt.bindLong(1, time)
                stmt.bindLong(2, id)
                stmt.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Total metres of road you have driven. */
    fun drivenMeters(): Double {
        readableDatabase.rawQuery("SELECT COALESCE(SUM(len), 0) FROM segments WHERE driven = 1", null).use { c ->
            return if (c.moveToFirst()) c.getDouble(0) else 0.0
        }
    }

    fun resetProgress() {
        writableDatabase.execSQL("UPDATE segments SET driven = 0, driven_at = NULL")
    }

    fun clearRoadCache() {
        val db = writableDatabase
        db.execSQL("DELETE FROM segments")
        db.execSQL("DELETE FROM ways")
        db.execSQL("DELETE FROM cells")
    }
}
