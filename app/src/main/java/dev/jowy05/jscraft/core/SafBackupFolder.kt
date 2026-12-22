package dev.jowy05.jscraft.core

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Carpeta elegida con el selector de Android (`ACTION_OPEN_DOCUMENT_TREE`). */
class SafBackupFolder(private val resolver: ContentResolver, private val treeUri: Uri) : BackupFolder {

    override fun list(): List<BackupFile> = guard {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val cursor = resolver.query(children, columns, null, null, null)
            ?: throw BackupFolderLostException("No se encuentra la carpeta de copias (¿borrada o tarjeta fuera?)")
        cursor.use { c ->
            val out = ArrayList<BackupFile>(c.count)
            while (c.moveToNext()) {
                if (c.getString(2) == Document.MIME_TYPE_DIR) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                out.add(BackupFile(uri.toString(), c.getString(1) ?: continue))
            }
            out
        }
    }

    override fun create(name: String): BackupFile = guard {
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        // Tipo genérico: con «application/zip» Android añadiría otro «.zip» detrás de «.part».
        val uri = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: throw IOException("la carpeta no deja crear archivos")
        BackupFile(uri.toString(), name)
    }

    override fun write(file: BackupFile, input: InputStream) = guard {
        val pfd = resolver.openFileDescriptor(Uri.parse(file.ref), "w") ?: throw IOException("no se pudo abrir el archivo nuevo")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                input.copyTo(out, 64 * 1024)
                try {
                    out.fd.sync()
                } catch (_: IOException) {
                    // Hay carpetas (nube, red) que no lo admiten; la copia se relee después igualmente.
                }
            }
        }
    }

    override fun open(file: BackupFile): InputStream = guard {
        resolver.openInputStream(Uri.parse(file.ref)) ?: throw IOException("no se pudo releer la copia")
    }

    override fun rename(file: BackupFile, newName: String): BackupFile = guard {
        val uri = DocumentsContract.renameDocument(resolver, Uri.parse(file.ref), newName)
            ?: throw IOException("la carpeta no deja cambiar nombres")
        val realName = resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        BackupFile(uri.toString(), realName.orEmpty())
    }

    override fun delete(file: BackupFile) = guard {
        if (!DocumentsContract.deleteDocument(resolver, Uri.parse(file.ref))) throw IOException("no se pudo borrar ${file.name}")
    }

    /** Los proveedores lanzan de todo; aquí queda en «carpeta perdida» o [IOException]. */
    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (e: SecurityException) {
        throw BackupFolderLostException("JS-Craft ya no tiene permiso para usar la carpeta de copias. Elígela otra vez", e)
    } catch (e: RuntimeException) {
        throw IOException(e.message ?: "la carpeta no responde", e)
    }
}
