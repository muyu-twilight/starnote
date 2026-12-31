package com.starnote.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.room.migration.Migration
import androidx.room.Room
import androidx.room.withTransaction
import androidx.core.content.edit
import androidx.sqlite.db.SupportSQLiteDatabase
import com.starnote.app.model.BlockType
import com.starnote.app.model.DeadlineFields
import com.starnote.app.model.LocalClock
import com.starnote.app.model.NoteStatus
import com.starnote.app.model.SortMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class SortPreference(val mode: SortMode, val reversed: Boolean)

/** 本机视图偏好：三个状态各自独立的排序方式/方向，以及回收站的删除时间方向。 */
class SortPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("starnote_sort_prefs", Context.MODE_PRIVATE)

    fun get(status: NoteStatus): SortPreference {
        val modeName = prefs.getString("mode_${status.name}", SortMode.CUSTOM.name)
        val mode = runCatching { SortMode.valueOf(modeName ?: SortMode.CUSTOM.name) }
            .getOrDefault(SortMode.CUSTOM)
        val reversed = prefs.getBoolean("rev_${status.name}", false)
        return SortPreference(mode, reversed)
    }

    fun set(status: NoteStatus, mode: SortMode, reversed: Boolean) {
        // 自定义没有方向，统一存 false，避免切换回来时残留。
        val rev = mode != SortMode.CUSTOM && reversed
        prefs.edit {
            putString("mode_${status.name}", mode.name)
            putBoolean("rev_${status.name}", rev)
        }
    }

    fun trashReversed(): Boolean = prefs.getBoolean("trash_reversed", false)

    fun setTrashReversed(reversed: Boolean) {
        prefs.edit { putBoolean("trash_reversed", reversed) }
    }
}

sealed interface ImageSource {
    data class FromUri(val uri: Uri) : ImageSource
    data class FromFile(val file: File) : ImageSource
}

class NoteRepository(context: Context) {
    private val appContext = context.applicationContext
    private val db: AppDatabase = Room.databaseBuilder(
        appContext,
        AppDatabase::class.java,
        AppDatabase.NAME,
    ).addMigrations(MIGRATION_1_2).build()

    private val noteDao = db.noteDao()
    private val blockDao = db.blockDao()
    private val imageDao = db.imageDao()
    private val editDraftDao = db.editDraftDao()

    private val writeMutex = Mutex()

    val filesDir: File get() = appContext.filesDir
    val imagesDir: File = File(appContext.filesDir, "images").apply { mkdirs() }
    val thumbsDir: File = File(appContext.filesDir, "thumbs").apply { mkdirs() }
    val sortPreferences = SortPreferences(appContext)

    fun observeNotes(): Flow<List<NoteEntity>> = noteDao.observeAll()
    fun observeBlocks(): Flow<List<BlockEntity>> = blockDao.observeAll()
    fun observeDraft(): Flow<NoteEntity?> = noteDao.observeDraft()
    fun observeEditDrafts(): Flow<List<EditDraftEntity>> = editDraftDao.observeAll()
    fun observeBlocksOf(noteId: String): Flow<List<BlockEntity>> = blockDao.observeByNote(noteId)

    suspend fun getNote(id: String): NoteEntity? = noteDao.getById(id)
    suspend fun getBlocks(noteId: String): List<BlockEntity> = blockDao.getByNote(noteId)
    suspend fun getImages(noteId: String): List<ImageEntity> = imageDao.getByNote(noteId)
    suspend fun getImage(id: String): ImageEntity? = imageDao.getById(id)
    suspend fun getEditDraft(baseNoteId: String): EditDraftEntity? = editDraftDao.getById(baseNoteId)
    suspend fun getEditDraftBlocks(baseNoteId: String): List<DraftBlockEntity> = editDraftDao.getBlocks(baseNoteId)
    suspend fun getEditDraftImages(baseNoteId: String): List<DraftImageEntity> = editDraftDao.getImages(baseNoteId)

    fun originalFile(image: ImageEntity): File = File(imagesDir, image.originalFile)
    fun thumbFile(image: ImageEntity): File = File(thumbsDir, image.thumbFile)

    private suspend fun nextCustomOrderLocked(status: NoteStatus, excludeId: String): Long {
        val max = noteDao.maxCustomOrder(status.name, excludeId)
        return (max ?: -1L) + 1L
    }

    /**
     * 保存编辑页的快照。
     * - 新条目：排到目标状态列表自定义顺序末尾（通常为待办）。
     * - 状态发生改变：排到目标列表自定义顺序末尾；其它情况保留原自定义位置。
     * - 不修改已进入回收站的条目。
     * - 只增删改数据库与图片文件，不额外改动传入的时间戳（由调用方按规则决定）。
     */
    suspend fun saveEditorNote(
        noteId: String,
        title: String,
        stars: Int,
        status: NoteStatus,
        createdAt: Long,
        updatedAt: Long,
        deadline: DeadlineFields,
        blocks: List<BlockEntity>,
        images: List<ImageEntity>,
        isDraft: Boolean,
        formalize: Boolean,
    ): NoteEntity? = writeMutex.withLock {
        val existing = noteDao.getById(noteId)
        if (existing?.deletedAt != null) return@withLock null
        val isDraftAfter = if (formalize) false else isDraft
        val customOrder = when {
            existing == null -> nextCustomOrderLocked(status, noteId)
            existing.status != status.name -> nextCustomOrderLocked(status, noteId)
            // 草稿转正时重新排到目标列表末尾：草稿序号不参与 maxCustomOrder，
            // 否则可能与草稿存在期间新进入该列表的正式条目重号。
            existing.isDraft && !isDraftAfter -> nextCustomOrderLocked(status, noteId)
            else -> existing.customOrder
        }
        val merged = NoteEntity(
            id = noteId,
            title = title,
            stars = stars.coerceIn(0, 5),
            status = status.name,
            customOrder = customOrder,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deadlineDate = deadline.deadlineDate,
            deadlineTime = deadline.deadlineTime,
            deadlineResolvedDate = deadline.deadlineResolvedDate,
            deletedAt = existing?.deletedAt,
            deleteSeq = existing?.deleteSeq,
            deletedFromStatus = existing?.deletedFromStatus,
            isDraft = isDraftAfter,
        )
        val orderedBlocks = blocks.mapIndexed { index, block -> block.copy(noteId = noteId, position = index) }
        val referencedImageIds = orderedBlocks
            .filter { it.type == BlockType.IMAGE.name }
            .mapNotNull { it.imageId }
            .toSet()
        db.withTransaction {
            noteDao.upsert(merged)
            if (images.isNotEmpty()) imageDao.upsertAll(images)
            val oldBlocks = blockDao.getByNote(noteId)
            val newIds = orderedBlocks.map { it.id }.toSet()
            val removed = oldBlocks.map { it.id }.filter { it !in newIds }
            if (removed.isNotEmpty()) blockDao.deleteByIds(removed)
            if (orderedBlocks.isNotEmpty()) blockDao.upsertAll(orderedBlocks)
        }
        // 清理不再被任何块引用的应用内图片副本与缩略图。
        val dbImages = imageDao.getByNote(noteId)
        for (image in dbImages) {
            if (image.id !in referencedImageIds) {
                imageDao.deleteById(image.id)
                deleteImageFiles(image)
            }
        }
        merged
    }

    // ---------- 已有正式条目的未保存草稿 ----------

    /**
     * 保存已有正式条目的未保存草稿（只写草稿表与私有图片，不改动正式条目）。
     * 草稿块/图片使用独立表，即使 id 与正式条目相同也不会互相覆盖。
     */
    suspend fun saveEditDraft(
        baseNoteId: String,
        title: String,
        stars: Int,
        status: NoteStatus,
        deadline: DeadlineFields,
        blocks: List<BlockEntity>,
        images: List<ImageEntity>,
        savedAt: Long = LocalClock.nowSeconds(),
    ) {
        writeMutex.withLock {
            val base = noteDao.getById(baseNoteId) ?: return@withLock
            if (base.deletedAt != null || base.isDraft) return@withLock
            val orderedDraftBlocks = blocks.mapIndexed { index, block ->
                DraftBlockEntity(
                    id = block.id,
                    baseNoteId = baseNoteId,
                    type = block.type,
                    position = index,
                    text = block.text,
                    checked = block.checked,
                    imageId = block.imageId,
                )
            }
            val draftImages = images.map { image ->
                DraftImageEntity(
                    id = image.id,
                    baseNoteId = baseNoteId,
                    originalFile = image.originalFile,
                    thumbFile = image.thumbFile,
                    mime = image.mime,
                    width = image.width,
                    height = image.height,
                    addedAt = image.addedAt,
                )
            }
            val referencedImageIds = orderedDraftBlocks
                .filter { it.type == BlockType.IMAGE.name }
                .mapNotNull { it.imageId }
                .toSet()
            db.withTransaction {
                editDraftDao.upsert(
                    EditDraftEntity(
                        baseNoteId = baseNoteId,
                        title = title,
                        stars = stars.coerceIn(0, 5),
                        status = status.name,
                        deadlineDate = deadline.deadlineDate,
                        deadlineTime = deadline.deadlineTime,
                        deadlineResolvedDate = deadline.deadlineResolvedDate,
                        savedAt = savedAt,
                    )
                )
                val oldBlocks = editDraftDao.getBlocks(baseNoteId)
                val newIds = orderedDraftBlocks.map { it.id }.toSet()
                val removedBlocks = oldBlocks.map { it.id }.filter { it !in newIds }
                if (removedBlocks.isNotEmpty()) editDraftDao.deleteBlocksByIds(removedBlocks)
                if (orderedDraftBlocks.isNotEmpty()) editDraftDao.upsertBlocks(orderedDraftBlocks)
                if (draftImages.isNotEmpty()) editDraftDao.upsertImages(draftImages)
            }
            val oldDraftImages = editDraftDao.getImages(baseNoteId)
            for (image in oldDraftImages) {
                if (image.id !in referencedImageIds) {
                    editDraftDao.deleteImagesByIds(listOf(image.id))
                    // 仅清理正式条目中不存在的新图片文件；原有图片的正式副本继续保留。
                    if (imageDao.getById(image.id) == null) deleteImageFiles(image)
                }
            }
        }
    }

    /** 丢弃已有条目的草稿：删除草稿表与本次新导入、正式条目中不存在的图片文件。 */
    suspend fun deleteEditDraft(baseNoteId: String) {
        writeMutex.withLock { deleteEditDraftLocked(baseNoteId) }
    }

    private suspend fun deleteEditDraftLocked(baseNoteId: String) {
        val draftImages = editDraftDao.getImages(baseNoteId)
        db.withTransaction {
            editDraftDao.deleteBlocksByNote(baseNoteId)
            editDraftDao.deleteImagesByNote(baseNoteId)
            editDraftDao.deleteById(baseNoteId)
        }
        draftImages.forEach { image ->
            if (imageDao.getById(image.id) == null) deleteImageFiles(image)
        }
    }

    /** 正式保存成功后删除草稿记录；草稿中的图片已转给正式条目，不能删除文件。 */
    suspend fun clearEditDraft(baseNoteId: String) {
        writeMutex.withLock {
            db.withTransaction {
                editDraftDao.deleteBlocksByNote(baseNoteId)
                editDraftDao.deleteImagesByNote(baseNoteId)
                editDraftDao.deleteById(baseNoteId)
            }
        }
    }

    /** 彻底删除条目及其全部块、图片记录、原图与缩略图。用于丢弃新建草稿、回收站永久删除与清空回收站。 */
    suspend fun deleteNoteCompletely(noteId: String) {
        writeMutex.withLock { deleteNoteCompletelyLocked(noteId) }
    }

    private suspend fun deleteNoteCompletelyLocked(noteId: String) {
        deleteEditDraftLocked(noteId)
        val images = imageDao.getByNote(noteId)
        db.withTransaction {
            blockDao.deleteByNote(noteId)
            imageDao.deleteByNote(noteId)
            noteDao.deleteById(noteId)
        }
        images.forEach { deleteImageFiles(it) }
    }

    /** 清空回收站：永久删除所有已删除条目及其图片、缩略图；不影响正常条目与草稿。 */
    suspend fun emptyTrash() {
        writeMutex.withLock {
            val trashed = noteDao.getAll().filter { it.deletedAt != null }
            trashed.forEach { note -> deleteNoteCompletelyLocked(note.id) }
        }
    }

    /** 移入回收站：记录删除时间（精确到秒）、进入顺序序号、删除前状态；不更新最后修改时间。 */
    suspend fun moveToTrash(noteId: String, nowSeconds: Long = LocalClock.nowSeconds()) {
        writeMutex.withLock {
            val note = noteDao.getById(noteId) ?: return@withLock
            if (note.deletedAt != null) return@withLock
            // 删除整条备忘录时，未保存的编辑草稿一并丢弃。
            deleteEditDraftLocked(noteId)
            val seq = (noteDao.maxDeleteSeq() ?: 0L) + 1L
            noteDao.upsert(
                note.copy(
                    deletedAt = nowSeconds,
                    deleteSeq = seq,
                    deletedFromStatus = note.status,
                    isDraft = false,
                )
            )
        }
    }

    /** 从回收站恢复：回到删除前状态，排到目标列表自定义顺序末尾；最后修改时间保持原值。 */
    suspend fun restoreFromTrash(noteId: String) {
        writeMutex.withLock {
            val note = noteDao.getById(noteId) ?: return@withLock
            if (note.deletedAt == null) return@withLock
            val target = runCatching { NoteStatus.valueOf(note.deletedFromStatus ?: note.status) }
                .getOrDefault(NoteStatus.TODO)
            val order = nextCustomOrderLocked(target, noteId)
            noteDao.upsert(
                note.copy(
                    status = target.name,
                    customOrder = order,
                    deletedAt = null,
                    deleteSeq = null,
                    deletedFromStatus = null,
                )
            )
        }
    }

    /** 拖动结束后固化当前列表的自定义顺序（0..n-1）；不改最后修改时间。 */
    suspend fun applyCustomOrder(orderedIds: List<String>) {
        writeMutex.withLock {
            val notes = orderedIds.mapNotNull { noteDao.getById(it) }
            db.withTransaction {
                orderedIds.forEachIndexed { index, id ->
                    val note = notes.firstOrNull { it.id == id } ?: return@forEachIndexed
                    if (note.deletedAt == null) {
                        noteDao.upsert(note.copy(customOrder = index.toLong()))
                    }
                }
            }
        }
    }

    private fun deleteImageFiles(image: ImageEntity) {
        deleteImageFiles(image.originalFile, image.thumbFile)
    }

    private fun deleteImageFiles(image: DraftImageEntity) {
        deleteImageFiles(image.originalFile, image.thumbFile)
    }

    private fun deleteImageFiles(originalFile: String, thumbFile: String) {
        runCatching { File(imagesDir, originalFile).delete() }
        runCatching { File(thumbsDir, thumbFile).delete() }
    }

    /** 丢弃一张尚未挂到任何正文块上的已导入图片（例如编辑页退出后导入才完成）。 */
    suspend fun discardImportedImage(image: ImageEntity) {
        deleteImageFiles(image)
    }

    /** 启动时清理异常中断留下的孤儿记录与文件；不触碰正常草稿。 */
    suspend fun cleanupOrphans() {
        writeMutex.withLock {
            runCatching {
                val notes = noteDao.getAll()
                val noteById = notes.associateBy { it.id }
                val noteIds = noteById.keys
                val blocks = blockDao.getAll()
                val orphanBlocks = blocks.filter { it.noteId !in noteIds }
                if (orphanBlocks.isNotEmpty()) blockDao.deleteByIds(orphanBlocks.map { it.id })
                val validBlocks = blocks.filter { it.noteId in noteIds }
                val referencedImageIds = validBlocks.filter { it.type == BlockType.IMAGE.name }
                    .mapNotNull { it.imageId }.toSet()
                val images = imageDao.getAll()
                val keepOriginal = HashSet<String>()
                val keepThumb = HashSet<String>()
                for (image in images) {
                    if (image.noteId !in noteIds || image.id !in referencedImageIds) {
                        imageDao.deleteById(image.id)
                        deleteImageFiles(image)
                    } else {
                        keepOriginal += image.originalFile
                        keepThumb += image.thumbFile
                    }
                }
                // 草稿：只保留“正式条目仍存在且未进回收站”的草稿；其它草稿清掉。
                val drafts = editDraftDao.getAll()
                val validDraftNoteIds = HashSet<String>()
                val allDraftImages = editDraftDao.getAllImages()
                for (draft in drafts) {
                    val base = noteById[draft.baseNoteId]
                    if (base == null || base.deletedAt != null || base.isDraft) {
                        editDraftDao.deleteBlocksByNote(draft.baseNoteId)
                        editDraftDao.deleteImagesByNote(draft.baseNoteId)
                        editDraftDao.deleteById(draft.baseNoteId)
                        allDraftImages.filter { it.baseNoteId == draft.baseNoteId }.forEach { image ->
                            if (imageDao.getById(image.id) == null) deleteImageFiles(image)
                        }
                    } else {
                        validDraftNoteIds += draft.baseNoteId
                    }
                }
                val orphanDraftBlocks = editDraftDao.getAllBlocks()
                    .filter { it.baseNoteId !in validDraftNoteIds }
                if (orphanDraftBlocks.isNotEmpty()) {
                    editDraftDao.deleteBlocksByIds(orphanDraftBlocks.map { it.id })
                }
                val orphanDraftImages = editDraftDao.getAllImages()
                    .filter { it.baseNoteId !in validDraftNoteIds }
                if (orphanDraftImages.isNotEmpty()) {
                    editDraftDao.deleteImagesByIds(orphanDraftImages.map { it.id })
                    orphanDraftImages.forEach { image ->
                        if (imageDao.getById(image.id) == null) deleteImageFiles(image)
                    }
                }
                // 有效草稿引用的图片文件（含本次新导入、正式条目中还没有的图片）必须保留。
                editDraftDao.getAllImages()
                    .filter { it.baseNoteId in validDraftNoteIds }
                    .forEach { image ->
                        keepOriginal += image.originalFile
                        keepThumb += image.thumbFile
                    }
                // 只清理启动前已存在超过 5 分钟的孤儿文件，避免与正在进行的图片导入竞争。
                val cutoff = System.currentTimeMillis() - 5 * 60 * 1000L
                imagesDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name !in keepOriginal && file.lastModified() < cutoff) {
                        runCatching { file.delete() }
                    }
                }
                thumbsDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name !in keepThumb && file.lastModified() < cutoff) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
    }

    /**
     * 从相册 Uri 或拍照临时文件导入一张图片：
     * 1. 校验并原样复制原图到应用私有 images/（不压缩、不改画质）；
     * 2. 用系统解码器生成最长边不超过 512px 的缩略图到 thumbs/；
     * 3. 任何无法读取/格式不支持/损坏/无法生成缩略图的情况都失败，不留下残缺数据。
     */
    suspend fun importImage(source: ImageSource, imageId: String, noteId: String): Result<ImageEntity> =
        withContext(Dispatchers.IO) {
        val tempFile = File(imagesDir, "import_$imageId.tmp")
        val thumbFile = File(thumbsDir, "$imageId.webp")
        var finalFile: File? = null
        try {
            val providerMime = when (source) {
                is ImageSource.FromUri -> runCatching { appContext.contentResolver.getType(source.uri) }.getOrNull()
                is ImageSource.FromFile -> null
            }?.lowercase(Locale.ROOT)

            // 1) 复制原始字节到临时文件。
            val input = when (source) {
                is ImageSource.FromUri -> appContext.contentResolver.openInputStream(source.uri)
                is ImageSource.FromFile -> source.file.inputStream()
            } ?: throw IOException("无法打开图片文件")
            input.use { src -> FileOutputStream(tempFile).use { dst -> src.copyTo(dst) } }
            if (!tempFile.exists() || tempFile.length() <= 0L) throw IOException("图片文件为空")

            // 2) 识别格式：以文件头为准，文件头不足以判断时才参考提供方 MIME。
            val sniffed = sniffImageMime(tempFile)
            val resolvedMime = sniffed ?: providerMime?.takeIf { it in ALLOWED_MIMES }
                ?: throw IOException("不支持的图片格式")
            if (resolvedMime !in ALLOWED_MIMES) throw IOException("不支持的图片格式")
            val ext = ALLOWED_MIMES.getValue(resolvedMime)

            // 3) 原样保留为最终原图文件名。
            val dest = File(imagesDir, "$imageId.$ext")
            if (!tempFile.renameTo(dest)) {
                tempFile.copyTo(dest, overwrite = true)
                tempFile.delete()
            }
            finalFile = dest

            // 4) 用系统 ImageDecoder 解码（处理 EXIF 方向）并生成缩略图。
            var width = 0
            var height = 0
            val sourceDecoder = ImageDecoder.createSource(dest)
            val bitmap: Bitmap = ImageDecoder.decodeBitmap(sourceDecoder) { decoder, info, _ ->
                width = info.size.width
                height = info.size.height
                if (width <= 0 || height <= 0) throw IOException("无法读取图片尺寸")
                val maxSide = max(width, height)
                if (maxSide > THUMB_MAX_SIDE) {
                    val scale = THUMB_MAX_SIDE.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        max(1, (width * scale).roundToInt()),
                        max(1, (height * scale).roundToInt()),
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
            try {
                val compressed = FileOutputStream(thumbFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, out)
                }
                if (!compressed || thumbFile.length() <= 0L) throw IOException("无法生成缩略图")
            } finally {
                bitmap.recycle()
            }

            val entity = ImageEntity(
                id = imageId,
                noteId = noteId,
                originalFile = dest.name,
                thumbFile = thumbFile.name,
                mime = resolvedMime,
                width = width,
                height = height,
                addedAt = LocalClock.nowSeconds(),
            )
            return@withContext Result.success(entity)
        } catch (e: Throwable) {
            runCatching { tempFile.delete() }
            runCatching { finalFile?.delete() }
            runCatching { thumbFile.delete() }
            if (e is kotlinx.coroutines.CancellationException) throw e
            return@withContext Result.failure(e)
        }
    }

    private fun sniffImageMime(file: File): String? {
        val header = ByteArray(16)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (read < 12) return null
        // JPEG: FF D8 FF
        if (header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (header.copyOfRange(0, 8).contentEquals(png)) return "image/png"
        // WebP: "RIFF" .... "WEBP"
        if (header.copyOfRange(0, 4).decodeToString() == "RIFF" &&
            header.copyOfRange(8, 12).decodeToString() == "WEBP"
        ) return "image/webp"
        // HEIF/HEIC: .... "ftyp" + 兼容品牌
        if (header.copyOfRange(4, 8).decodeToString() == "ftyp") {
            val brand = header.copyOfRange(8, 12).decodeToString().lowercase(Locale.ROOT)
            if (brand in HEIF_BRANDS) return if (brand.startsWith("hei") || brand == "mif1" || brand == "msf1") "image/heif" else null
        }
        return null
    }

    companion object {
        /** v2 增加已有正式条目的未保存编辑草稿表；不破坏 v1 已有数据。 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `edit_drafts` (" +
                        "`baseNoteId` TEXT NOT NULL, `title` TEXT NOT NULL, `stars` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, `deadlineDate` INTEGER, `deadlineTime` INTEGER, " +
                        "`deadlineResolvedDate` INTEGER, `savedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`baseNoteId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `draft_blocks` (" +
                        "`id` TEXT NOT NULL, `baseNoteId` TEXT NOT NULL, `type` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, `text` TEXT NOT NULL, `checked` INTEGER NOT NULL, " +
                        "`imageId` TEXT, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_draft_blocks_baseNoteId` ON `draft_blocks` (`baseNoteId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `draft_images` (" +
                        "`id` TEXT NOT NULL, `baseNoteId` TEXT NOT NULL, `originalFile` TEXT NOT NULL, " +
                        "`thumbFile` TEXT NOT NULL, `mime` TEXT NOT NULL, `width` INTEGER NOT NULL, " +
                        "`height` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_draft_images_baseNoteId` ON `draft_images` (`baseNoteId`)"
                )
            }
        }

        private const val THUMB_MAX_SIDE = 512
        private val ALLOWED_MIMES = mapOf(
            "image/jpeg" to "jpg",
            "image/jpg" to "jpg",
            "image/png" to "png",
            "image/webp" to "webp",
            "image/heif" to "heif",
            "image/heic" to "heic",
            "image/heif-sequence" to "heif",
            "image/heic-sequence" to "heic",
        )
        private val HEIF_BRANDS = setOf(
            "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1",
        )
    }
}
