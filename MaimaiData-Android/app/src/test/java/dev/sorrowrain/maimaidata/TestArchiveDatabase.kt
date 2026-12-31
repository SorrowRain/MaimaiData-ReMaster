package dev.sorrowrain.maimaidata

import dev.sorrowrain.maimaidata.services.ArchiveDatabase
import java.io.File
import java.sql.DriverManager
import java.sql.PreparedStatement

/** Run repository tests against real SQLite in the local JVM. No android.jar stubs. */
internal class TestArchiveDatabase(file: File, create: Boolean) : ArchiveDatabase {
    private val db = DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath.also {
        check(create || file.isFile)
    })
    private val statements = mutableMapOf<String, PreparedStatement>()

    init {
        db.createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
    }

    private fun prepare(sql: String, args: Array<out Any?>): PreparedStatement {
        val statement = statements.getOrPut(sql) { db.prepareStatement(sql) }
        statement.clearParameters()
        args.forEachIndexed { i, value -> statement.setObject(i + 1, value) }
        return statement
    }

    override fun run(sql: String, vararg args: Any?) {
        prepare(sql, args).execute()
    }

    override fun rows(sql: String, vararg args: String): List<List<String?>> =
        prepare(sql, args).executeQuery().use { result ->
            val count = result.metaData.columnCount
            buildList {
                while (result.next()) add(List(count) { result.getString(it + 1) })
            }
        }

    override fun begin() = run("BEGIN IMMEDIATE")
    override fun commit() = run("COMMIT")
    override fun rollback() = run("ROLLBACK")

    override fun close() {
        statements.values.forEach { it.close() }
        db.close()
    }
}
