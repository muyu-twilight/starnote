package com.starnote.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.starnote.app.model.DeadlineFields
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val id: String,
    val title: String,
    val stars: Int,
    /** NoteStatus.name */
    val status: String,
    /** 当前所在状态列表中的自定义顺序位置。 */
    val customOrder: Long,
    /** 本地秒，内部精确到秒。 */
    val createdAt: Long,
    val updatedAt: Long,
    val deadlineDate: Long? = null,
    val deadlineTime: Int? = null,
    /** 仅时间 deadline 解析出的固定本地日期（epochDay）。 */
    val deadlineResolvedDate: Long? = null,
    /** 非空表示在回收站中。 */
    val deletedAt: Long? = null,
    /** 进入回收站的操作序号，用于同一删除秒内的先后排序。 */
    val deleteSeq: Long? = null,
    /** 删除前状态（NoteStatus.name）。 */
    val deletedFromStatus: String? = null,
    /** 尚未离开新建页的草稿；不显示在任何列表、不参与搜索。 */
    val isDraft: Boolean = false,
) {
    fun deadlineFields(): DeadlineFields = DeadlineFields(deadlineDate, deadlineTime, deadlineResolvedDate)
}

@Entity(
    tableName = "blocks",
    indices = [Index("noteId")],
)
data class BlockEntity(
    @PrimaryKey val id: String,
    val noteId: String,
    /** BlockType.name */
    val type: String,
    val position: Int,
    val text: String = "",
    val checked: Boolean = false,
    val imageId: String? = null,
)

@Entity(
    tableName = "images",
    indices = [Index("noteId")],
)
data class ImageEntity(
    @PrimaryKey val id: String,
    val noteId: String,
    /** 应用私有目录 images/ 下的文件名；只存文件名，便于系统备份恢复到新设备后重新定位。 */
    val originalFile: String,
    /** 应用私有目录 thumbs/ 下的缩略图文件名。 */
    val thumbFile: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val addedAt: Long,
)

/** 已有正式条目的未保存修改草稿（进程中断后用于恢复继续编辑）。 */
@Entity(tableName = "edit_drafts")
data class EditDraftEntity(
    @PrimaryKey val baseNoteId: String,
    val title: String,
    val stars: Int,
    /** NoteStatus.name */
    val status: String,
    val deadlineDate: Long? = null,
    val deadlineTime: Int? = null,
    val deadlineResolvedDate: Long? = null,
    /** 草稿最后一次写入时间（本地秒），用于草稿列表排序。 */
    val savedAt: Long,
)

@Entity(
    tableName = "draft_blocks",
    indices = [Index("baseNoteId")],
)
data class DraftBlockEntity(
    @PrimaryKey val id: String,
    val baseNoteId: String,
    val type: String,
    val position: Int,
    val text: String = "",
    val checked: Boolean = false,
    val imageId: String? = null,
)

@Entity(
    tableName = "draft_images",
    indices = [Index("baseNoteId")],
)
data class DraftImageEntity(
    @PrimaryKey val id: String,
    val baseNoteId: String,
    val originalFile: String,
    val thumbFile: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val addedAt: Long,
)

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes")
    fun observeAll(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes")
    suspend fun getAll(): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getById(id: String): NoteEntity?

    @Query("SELECT * FROM notes WHERE isDraft = 1 LIMIT 1")
    fun observeDraft(): Flow<NoteEntity?>

    @Upsert
    suspend fun upsert(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT MAX(customOrder) FROM notes WHERE status = :status AND deletedAt IS NULL AND isDraft = 0 AND id != :excludeId")
    suspend fun maxCustomOrder(status: String, excludeId: String): Long?

    @Query("SELECT MAX(deleteSeq) FROM notes")
    suspend fun maxDeleteSeq(): Long?
}

@Dao
interface BlockDao {
    @Query("SELECT * FROM blocks")
    fun observeAll(): Flow<List<BlockEntity>>

    @Query("SELECT * FROM blocks")
    suspend fun getAll(): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE noteId = :noteId ORDER BY position ASC")
    suspend fun getByNote(noteId: String): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE noteId = :noteId ORDER BY position ASC")
    fun observeByNote(noteId: String): Flow<List<BlockEntity>>

    @Upsert
    suspend fun upsertAll(blocks: List<BlockEntity>)

    @Query("DELETE FROM blocks WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM blocks WHERE noteId = :noteId")
    suspend fun deleteByNote(noteId: String)
}

@Dao
interface ImageDao {
    @Query("SELECT * FROM images WHERE noteId = :noteId")
    suspend fun getByNote(noteId: String): List<ImageEntity>

    @Query("SELECT * FROM images WHERE id = :id")
    suspend fun getById(id: String): ImageEntity?

    @Query("SELECT * FROM images")
    suspend fun getAll(): List<ImageEntity>

    @Upsert
    suspend fun upsert(image: ImageEntity)

    @Upsert
    suspend fun upsertAll(images: List<ImageEntity>)

    @Query("DELETE FROM images WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM images WHERE noteId = :noteId")
    suspend fun deleteByNote(noteId: String)
}

@Dao
interface EditDraftDao {
    @Query("SELECT * FROM edit_drafts ORDER BY savedAt DESC")
    fun observeAll(): Flow<List<EditDraftEntity>>

    @Query("SELECT * FROM edit_drafts")
    suspend fun getAll(): List<EditDraftEntity>

    @Query("SELECT * FROM edit_drafts WHERE baseNoteId = :baseNoteId")
    suspend fun getById(baseNoteId: String): EditDraftEntity?

    @Upsert
    suspend fun upsert(draft: EditDraftEntity)

    @Query("DELETE FROM edit_drafts WHERE baseNoteId = :baseNoteId")
    suspend fun deleteById(baseNoteId: String)

    @Query("SELECT * FROM draft_blocks WHERE baseNoteId = :baseNoteId ORDER BY position ASC")
    suspend fun getBlocks(baseNoteId: String): List<DraftBlockEntity>

    @Query("SELECT * FROM draft_blocks")
    suspend fun getAllBlocks(): List<DraftBlockEntity>

    @Upsert
    suspend fun upsertBlocks(blocks: List<DraftBlockEntity>)

    @Query("DELETE FROM draft_blocks WHERE id IN (:ids)")
    suspend fun deleteBlocksByIds(ids: List<String>)

    @Query("DELETE FROM draft_blocks WHERE baseNoteId = :baseNoteId")
    suspend fun deleteBlocksByNote(baseNoteId: String)

    @Query("SELECT * FROM draft_images WHERE baseNoteId = :baseNoteId")
    suspend fun getImages(baseNoteId: String): List<DraftImageEntity>

    @Query("SELECT * FROM draft_images")
    suspend fun getAllImages(): List<DraftImageEntity>

    @Upsert
    suspend fun upsertImages(images: List<DraftImageEntity>)

    @Query("DELETE FROM draft_images WHERE id IN (:ids)")
    suspend fun deleteImagesByIds(ids: List<String>)

    @Query("DELETE FROM draft_images WHERE baseNoteId = :baseNoteId")
    suspend fun deleteImagesByNote(baseNoteId: String)
}

@Database(
    entities = [
        NoteEntity::class,
        BlockEntity::class,
        ImageEntity::class,
        EditDraftEntity::class,
        DraftBlockEntity::class,
        DraftImageEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun blockDao(): BlockDao
    abstract fun imageDao(): ImageDao
    abstract fun editDraftDao(): EditDraftDao

    companion object {
        const val NAME = "starnote.db"
    }
}
