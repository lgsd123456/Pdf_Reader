package com.example.pdfreader.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "page_text_corrections", primaryKeys = ["bookId", "pageIndex"])
data class PageTextCorrection(
    val bookId: Long,
    val pageIndex: Int,
    val text: String
)

@Entity(
    tableName = "bookmarks",
    indices = [Index(value = ["bookId", "createdAt"])]
)
data class Bookmark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val pageIndex: Int,
    val label: String,
    val createdAt: Long
)
