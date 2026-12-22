package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.BackupFile
import dev.jowy05.jscraft.core.BackupFolder
import dev.jowy05.jscraft.core.BackupFolderLostException
import dev.jowy05.jscraft.core.ExternalBackupResult
import dev.jowy05.jscraft.core.ExternalBackupRunner
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Copias completas en una carpeta externa: rotación, fallos a medias y permiso perdido. */
class ExternalBackupTest {
    private val temp = File.createTempFile("jscraft-copia", ".zip")
    private val content = ByteArray(200_000) { (it * 31).toByte() }
    private val t0 = 1_766_400_000_000L
    private val hour = 3_600_000L

    @After
    fun cleanUp() {
        temp.delete()
    }

    /** Carpeta en memoria con fallos a la carta. */
    private class FakeFolder : BackupFolder {
        val files = LinkedHashMap<String, ByteArray>()
        var permission = true
        var losePermissionOnWrite = false
        var writeLimit = Int.MAX_VALUE
        var corrupt = false
        var failRename = false
        var renameSuffix = ""
        var failDelete: (String) -> Boolean = { false }
        var hidden: String? = null

        private fun check() {
            if (!permission) throw BackupFolderLostException("sin permiso")
        }

        fun put(vararg names: String) = names.forEach { files[it] = byteArrayOf(1) }

        override fun list(): List<BackupFile> {
            check()
            return files.keys.filter { it != hidden }.map { BackupFile(it, it) }
        }

        override fun create(name: String): BackupFile {
            check()
            files[name] = ByteArray(0)
            return BackupFile(name, name)
        }

        override fun write(file: BackupFile, input: InputStream) {
            check()
            val all = input.readBytes()
            files[file.ref] = all.copyOf(minOf(all.size, writeLimit))
            if (losePermissionOnWrite) permission = false
            check()
            if (all.size > writeLimit) throw IOException("No space left on device")
            if (corrupt) files.getValue(file.ref)[100]++
        }

        override fun open(file: BackupFile): InputStream {
            check()
            return ByteArrayInputStream(files.getValue(file.ref))
        }

        override fun rename(file: BackupFile, newName: String): BackupFile {
            check()
            if (failRename) throw IOException("no se puede renombrar")
            val name = newName + renameSuffix
            files[name] = files.remove(file.ref)!!
            return BackupFile(name, name)
        }

        override fun delete(file: BackupFile) {
            check()
            if (failDelete(file.name)) throw IOException("bloqueado")
            files.remove(file.ref) ?: throw IOException("no existe")
        }
    }

    private fun name(hours: Int, id: String = "mc") = ExternalBackupRunner.fileName(id, t0 + hours * hour)

    private fun backup(
        folder: BackupFolder,
        hours: Int,
        keep: Int = 3,
        export: (File) -> Pair<Boolean, String> = { it.writeBytes(content); true to "ok" }
    ): ExternalBackupResult = ExternalBackupRunner.run(folder, "mc", keep, t0 + hours * hour, temp, export)

    private fun folderWithThree() = FakeFolder().apply { put(name(1), name(2), name(3)) }

    private fun assertKeptOldOnes(folder: FakeFolder) =
        assertEquals(setOf(name(1), name(2), name(3)), folder.files.keys.toSet())

    @Test
    fun keepsOnlyTheNewestBackups() {
        val folder = FakeFolder()
        for (h in 1..5) assertTrue(backup(folder, h).ok)
        assertEquals(setOf(name(3), name(4), name(5)), folder.files.keys.toSet())
        assertArrayEquals(content, folder.files[name(5)])
        assertFalse("El temporal no se queda en la app", temp.exists())
    }

    @Test
    fun loweringTheLimitDeletesTheExcessAndZeroStillKeepsTheNewOne() {
        val folder = folderWithThree()
        assertTrue(backup(folder, 4, keep = 0).ok)
        assertEquals(setOf(name(4)), folder.files.keys.toSet())
    }

    @Test
    fun rotationNeverTouchesOtherFiles() {
        val others = arrayOf(
            name(1, "mc-2"), name(1, "mc_2"), "fotos.zip", "jscraft_mc_.zip", "jscraft_mc_20250101-000000Z (1).zip",
            "jscraft_mc_20250101-000000Z.txt", "jscraft_mc_mi-copia.zip", name(1, "mc-2") + ".part"
        )
        val folder = folderWithThree().apply { put(*others) }
        assertTrue(backup(folder, 4, keep = 1).ok)
        assertEquals(others.toSet() + name(4), folder.files.keys.toSet())
    }

    @Test
    fun newBackupSurvivesAClockSetBack() {
        val folder = folderWithThree()
        assertTrue(backup(folder, -100, keep = 2).ok)
        assertEquals(setOf(name(-100), name(3)), folder.files.keys.toSet())
    }

    @Test
    fun twoBackupsInTheSameSecondDoNotCollide() {
        val folder = FakeFolder()
        assertTrue(backup(folder, 1).ok)
        assertTrue(backup(folder, 1).ok)
        assertEquals(2, folder.files.size)
    }

    @Test
    fun failuresHalfwayKeepEveryGoodBackup() {
        val failures = mapOf<String, FakeFolder.() -> Unit>(
            "disco lleno" to { writeLimit = 1000 },
            "copia corrupta" to { corrupt = true },
            "sin renombrar" to { failRename = true },
            "nombre cambiado" to { renameSuffix = ".bin" }
        )
        for ((case, breakIt) in failures) {
            val folder = folderWithThree().apply(breakIt)
            val result = backup(folder, 4, keep = 1)
            assertFalse(case, result.ok)
            assertFalse(case, result.needsFolder)
            assertKeptOldOnes(folder)
            assertFalse(case, temp.exists())
        }
    }

    @Test
    fun failedExportWritesNothingAndExplainsWhy() {
        val folder = folderWithThree()
        val result = backup(folder, 4, keep = 1) { false to "Detén el servidor primero" }
        assertFalse(result.ok)
        assertEquals("Detén el servidor primero", result.message)
        assertKeptOldOnes(folder)
    }

    @Test
    fun leftoverFromAKilledAppIsNotABackupAndGetsCleaned() {
        val folder = FakeFolder().apply { put(name(1), name(2) + ".part") }
        assertEquals(listOf(name(1)), ExternalBackupRunner.backupsOf("mc", folder.list()).map { it.file.name })
        assertTrue(backup(folder, 3, keep = 2).ok)
        assertEquals(setOf(name(1), name(3)), folder.files.keys.toSet())
    }

    @Test
    fun lostPermissionIsReportedBeforeExporting() {
        val folder = folderWithThree().apply { permission = false }
        var exported = false
        val result = backup(folder, 4) { exported = true; true to "ok" }
        assertFalse(result.ok)
        assertTrue(result.needsFolder)
        assertFalse(exported)
        assertKeptOldOnes(folder)
    }

    @Test
    fun permissionLostWhileWritingKeepsEveryGoodBackup() {
        val folder = folderWithThree().apply { losePermissionOnWrite = true }
        val result = backup(folder, 4, keep = 1)
        assertFalse(result.ok)
        assertTrue(result.needsFolder)
        assertTrue(folder.files.keys.containsAll(setOf(name(1), name(2), name(3))))
        assertFalse("Lo que quedó a medias no cuenta como copia", name(4) in folder.files)
    }

    @Test
    fun oldBackupThatCannotBeDeletedDoesNotSpoilTheNewOne() {
        val folder = folderWithThree().apply { failDelete = { it == name(1) } }
        val result = backup(folder, 4, keep = 1)
        assertTrue(result.ok)
        assertTrue(result.message, "No se pudieron borrar 1" in result.message)
        assertEquals(setOf(name(1), name(4)), folder.files.keys.toSet())
    }

    @Test
    fun incompleteListingDeletesNothing() {
        val folder = folderWithThree().apply { hidden = name(4) }
        assertTrue(backup(folder, 4, keep = 1).ok)
        assertEquals(4, folder.files.size)
    }

    @Test
    fun backupsAreListedNewestFirstWithTheirDate() {
        val list = ExternalBackupRunner.backupsOf("mc", listOf(name(1), name(3), name(2)).map { BackupFile(it, it) })
        assertEquals(listOf(3, 2, 1).map { t0 + it * hour }, list.map { it.createdAtMs })
    }
}
