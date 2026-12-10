package com.example.pdfreader.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE id = :id")
    fun observeById(id: Long): Flow<Book?>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun getById(id: Long): Book?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(book: Book): Long

    @Update
    suspend fun update(book: Book)

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM page_text_corrections WHERE bookId = :bookId AND pageIndex = :pageIndex")
    suspend fun getPageTextCorrection(bookId: Long, pageIndex: Int): PageTextCorrection?

    @Query("SELECT * FROM page_text_corrections WHERE bookId = :bookId AND pageIndex = :pageIndex")
    fun observePageTextCorrection(bookId: Long, pageIndex: Int): Flow<PageTextCorrection?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePageTextCorrection(correction: PageTextCorrection)

    @Query("DELETE FROM page_text_corrections WHERE bookId = :bookId AND pageIndex = :pageIndex")
    suspend fun deletePageTextCorrection(bookId: Long, pageIndex: Int)

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeBookmarks(bookId: Long): Flow<List<Bookmark>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: Bookmark)

    @Query("DELETE FROM bookmarks WHERE id = :bookmarkId AND bookId = :bookId")
    suspend fun deleteBookmark(bookId: Long, bookmarkId: Long)
}
