package dev.sorrowrain.starfold.services

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.Closeable
import java.io.File

/** All production and JVM test statements share one implementation and schema. */
internal interface ArchiveDatabase : Closeable {
    fun run(sql: String, vararg args: Any?)
    fun rows(sql: String, vararg args: String): List<List<String?>>
    fun scalar(sql: String, vararg args: String): String? = rows(sql, *args).firstOrNull()?.first()
    fun begin()
    fun commit()
    fun rollback()

    fun transaction(owner: String, ticket: SyncGenerations.Ticket? = null, body: () -> Unit) {
        begin()
        var ended = false
        try {
            body()
            // Keep the generation lock out of the inserts. endTransaction itself ends
            // the transaction even if an I/O error surfaces during COMMIT.
            fun finish() {
                ended = true
                commit()
            }
            if (ticket == null) finish() else ticket.commit(owner) { finish() }
        } catch (error: Throwable) {
            // SQLITE_FULL can roll back the transaction itself. A redundant rollback
            // must not replace the original failure with "no transaction is active".
            if (!ended) {
                try { rollback() }
                catch (rollbackError: Throwable) { error.addSuppressed(rollbackError) }
            }
            throw error
        }
    }
}

/** AndroidX owns the platform database and its statement cache. Existing archives
 * must fail closed on corruption or version changes, including during helper recovery. */
internal class AndroidArchiveDatabase(context: Context, file: File, create: Boolean) : ArchiveDatabase {
    private val helper: SupportSQLiteOpenHelper
    private val db: SupportSQLiteDatabase

    init {
        if (!create && !file.isFile) throw RecordRepository.Failure.Unreadable()
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                db.setForeignKeyConstraintsEnabled(true)
                db.execSQL("PRAGMA synchronous=FULL")
            }
            override fun onCreate(db: SupportSQLiteDatabase) {
                if (!create) throw RecordRepository.Failure.Unreadable()
                // Only a private staging file is new. Schema and import share one transaction.
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                throw RecordRepository.Failure.Unreadable()
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                throw RecordRepository.Failure.Unreadable()
            override fun onCorruption(db: SupportSQLiteDatabase) = throw RecordRepository.Failure.Unreadable()
        }
        helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(file.absolutePath)
                .callback(callback).allowDataLossOnRecovery(false).build()
        )
        try {
            db = helper.writableDatabase
        } catch (error: Throwable) {
            helper.close()
            throw error
        }
    }

    override fun run(sql: String, vararg args: Any?) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args)
    }

    override fun rows(sql: String, vararg args: String) = db.query(sql, args).readRows()

    override fun begin() = db.beginTransaction()
    override fun commit() {
        db.setTransactionSuccessful()
        db.endTransaction()
    }
    override fun rollback() = db.endTransaction()
    override fun close() = helper.close()
}

/** A helper's readableDatabase can open writable and run migrations. The platform
 * default corruption handler also deletes files, so explicitly fail closed here. */
internal class ReadOnlyArchiveDatabase(file: File) : ArchiveDatabase {
    private val db = SQLiteDatabase.openDatabase(
        file.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
    ) { throw RecordRepository.Failure.Unreadable() }

    override fun rows(sql: String, vararg args: String) = db.rawQuery(sql, args).readRows()
    override fun run(sql: String, vararg args: Any?) = throw RecordRepository.Failure.Unreadable()
    override fun begin() = throw RecordRepository.Failure.Unreadable()
    override fun commit() = throw RecordRepository.Failure.Unreadable()
    override fun rollback() = throw RecordRepository.Failure.Unreadable()
    override fun close() = db.close()
}

private fun Cursor.readRows() = use { cursor ->
    buildList {
        while (cursor.moveToNext()) add(List(cursor.columnCount) {
            if (cursor.getType(it) == Cursor.FIELD_TYPE_FLOAT) cursor.getDouble(it).toString() else cursor.getString(it)
        })
    }
}

internal object ArchiveSQL {
    // Existing v1 archives acquire this optional index only after a successful score commit.
    const val indexScoreEnds = "CREATE INDEX IF NOT EXISTS score_end_sequence ON display_scores(end_seq)"

    val schema = listOf(
        "CREATE TABLE archive(owner TEXT PRIMARY KEY, generation TEXT NOT NULL, current_count INTEGER NOT NULL, cleanup_pending INTEGER NOT NULL)",
        "CREATE TABLE legacy_files(name TEXT PRIMARY KEY, valid INTEGER NOT NULL, damaged INTEGER NOT NULL, baselines INTEGER NOT NULL)",
        "CREATE TABLE legacy_variants(name TEXT NOT NULL, position INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(name,position))",
        "CREATE TABLE batches(seq INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, observed_ms INTEGER NOT NULL, mode TEXT NOT NULL, record_count INTEGER NOT NULL, played_songs INTEGER NOT NULL, baseline INTEGER NOT NULL, cn INTEGER, b35 INTEGER, b15 INTEGER, catalog TEXT, rules TEXT)",
        "CREATE INDEX pending_rating ON batches(seq) WHERE cn IS NULL",
        "CREATE TABLE display_scores(chart_key TEXT NOT NULL, first_seq INTEGER NOT NULL, end_seq INTEGER, song_id INTEGER NOT NULL, level_index INTEGER NOT NULL, type TEXT NOT NULL, achievements REAL NOT NULL, dx_score INTEGER NOT NULL, fc TEXT NOT NULL, fs TEXT NOT NULL, rate TEXT NOT NULL, ds REAL NOT NULL, level TEXT NOT NULL, ra INTEGER NOT NULL, title TEXT NOT NULL, PRIMARY KEY(chart_key,first_seq))",
        "CREATE UNIQUE INDEX current_scores ON display_scores(chart_key) WHERE end_seq IS NULL",
        "CREATE TABLE scopes(digest TEXT PRIMARY KEY, ordered_keys TEXT NOT NULL)",
        "CREATE TABLE observations(seq INTEGER REFERENCES batches, ordinal INTEGER NOT NULL, source TEXT NOT NULL, binding TEXT NOT NULL, version INTEGER NOT NULL, observed_ms INTEGER NOT NULL, coverage TEXT NOT NULL, parser INTEGER NOT NULL, scope TEXT REFERENCES scopes, PRIMARY KEY(seq,ordinal), UNIQUE(seq,source,binding,version))",
        "CREATE TABLE chart_versions(source TEXT NOT NULL, binding TEXT NOT NULL, version INTEGER NOT NULL, chart_key TEXT NOT NULL, seq INTEGER REFERENCES batches, song_id INTEGER NOT NULL, level_index INTEGER NOT NULL, type TEXT, achievements TEXT, dx_score INTEGER, play_count INTEGER, rate TEXT, fc TEXT, fs TEXT, fields TEXT NOT NULL, PRIMARY KEY(source,binding,version,chart_key,seq))",
        "CREATE TABLE profile_versions(id INTEGER PRIMARY KEY, source TEXT NOT NULL, binding TEXT NOT NULL, version INTEGER NOT NULL, seq INTEGER NOT NULL REFERENCES batches, digest TEXT NOT NULL, UNIQUE(source,binding,version,seq))",
        "CREATE TABLE profile_fields(profile INTEGER NOT NULL REFERENCES profile_versions, name TEXT NOT NULL, kind TEXT NOT NULL, value, PRIMARY KEY(profile,name))",
        "CREATE INDEX field_history ON profile_fields(name,profile)",
        "PRAGMA user_version=1"
    )

    const val selectScores = "SELECT chart_key,song_id,level_index,type,achievements,dx_score,fc,fs,rate,ds,level,ra,title FROM display_scores"
    const val insertScore = "INSERT INTO display_scores(chart_key,first_seq,song_id,level_index,type,achievements,dx_score,fc,fs,rate,ds,level,ra,title) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)"

    const val insertChart = """
    INSERT INTO chart_versions SELECT ?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15
    WHERE NOT EXISTS (
        SELECT 1 FROM (SELECT * FROM chart_versions
            WHERE source=?1 AND binding=?2 AND version=?3 AND chart_key=?4 ORDER BY seq DESC LIMIT 1)
        WHERE song_id=?6 AND level_index=?7 AND type IS ?8 AND achievements IS ?9 AND dx_score IS ?10
          AND play_count IS ?11 AND rate IS ?12 AND fc IS ?13 AND fs IS ?14 AND fields=?15
    )
    """

    const val insertProfile = """
    INSERT INTO profile_versions(source,binding,version,seq,digest) SELECT ?1,?2,?3,?4,?5
    WHERE (SELECT digest FROM profile_versions WHERE source=?1 AND binding=?2 AND version=?3 ORDER BY seq DESC LIMIT 1) IS NOT ?5
    """
}
