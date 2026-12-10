package com.example.pdfreader.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class BooksRepository(private val context: Context, private val dao: BookDao) {
    fun books(): Flow<List<Book>> = dao.observeAll()
    fun book(id: Long): Flow<Book?> = dao.observeById(id)
    fun bookmarks(bookId: Long): Flow<List<Bookmark>> = dao.observeBookmarks(bookId)

    suspend fun addFromUri(uri: Uri): Long {
        val resolver = context.contentResolver
        val name = queryDisplayName(resolver, uri) ?: "未命名"
        val now = System.currentTimeMillis()
        val totalPages = queryPageCount(resolver, uri)
        val book = Book(
            title = name,
            uri = uri.toString(),
            addedAt = now,
            lastOpenedPage = 0,
            totalPages = totalPages
        )
        return dao.insert(book)
    }

    suspend fun updateLastPage(id: Long, page: Int, totalPages: Int) {
        val current = dao.getById(id)
        if (current != null) {
            dao.update(current.copy(lastOpenedPage = page, totalPages = totalPages))
        }
    }

    suspend fun relinkBook(id: Long, uri: Uri): Boolean {
        val current = dao.getById(id) ?: return false
        val totalPages = try {
            queryPageCount(context.contentResolver, uri)
        } catch (_: Exception) {
            0
        }
        if (totalPages <= 0) return false
        dao.update(current.copy(uri = uri.toString()))
        return true
    }

    suspend fun pageTextCorrection(bookId: Long, pageIndex: Int): String? =
        dao.getPageTextCorrection(bookId, pageIndex)?.text

    fun observePageTextCorrection(bookId: Long, pageIndex: Int): Flow<PageTextCorrection?> =
        dao.observePageTextCorrection(bookId, pageIndex)

    suspend fun savePageTextCorrection(bookId: Long, pageIndex: Int, text: String) {
        dao.savePageTextCorrection(PageTextCorrection(bookId, pageIndex, text))
    }

    suspend fun deletePageTextCorrection(bookId: Long, pageIndex: Int) {
        dao.deletePageTextCorrection(bookId, pageIndex)
    }

    suspend fun addBookmark(bookId: Long, pageIndex: Int, label: String) {
        dao.insertBookmark(
            Bookmark(bookId = bookId, pageIndex = pageIndex, label = label, createdAt = System.currentTimeMillis())
        )
    }

    suspend fun deleteBookmark(bookId: Long, bookmarkId: Long) {
        dao.deleteBookmark(bookId, bookmarkId)
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && index >= 0) return c.getString(index)
        }
        return null
    }

    private suspend fun queryPageCount(resolver: ContentResolver, uri: Uri): Int {
        return withContext(Dispatchers.IO) {
            try {
                val pfd = resolver.openFileDescriptor(uri, "r") ?: return@withContext 0
                pfd.use { descriptor ->
                    android.graphics.pdf.PdfRenderer(descriptor).use { renderer ->
                        renderer.pageCount
                    }
                }
            } catch (_: Exception) {
                0
            }
        }
    }
}
