package com.starnote.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.starnote.app.data.NoteEntity
import com.starnote.app.domain.isOverdue
import com.starnote.app.model.LocalClock
import com.starnote.app.model.NoteStatus
import com.starnote.app.ui.theme.StarColors
import kotlinx.coroutines.delay
import java.time.LocalDateTime

/**
 * 五颗星：实心数量 = 星级，其余为灰色空心星。
 * interactive=true 时点击第 n 颗星设为 n 星。
 */
@Composable
fun StarRow(
    stars: Int,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    onStarClick: ((Int) -> Unit)? = null,
    starSize: Int = 22,
) {
    val dark = isSystemInDarkTheme()
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        for (index in 1..5) {
            val filled = index <= stars
            Text(
                text = if (filled) "★" else "☆",
                fontSize = starSize.sp,
                color = if (filled) StarColors.starFilled(dark) else StarColors.starEmpty(dark),
                fontWeight = FontWeight.Normal,
                modifier = Modifier
                    .semantics { contentDescription = "第 $index 颗星" }
                    .then(
                        if (interactive) {
                            Modifier.clickable(onClick = { onStarClick?.invoke(index) })
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = 2.dp),
            )
        }
    }
}

/** 状态列表卡片。onDelete 为 null 时不提供“更多”菜单。 */
@Composable
fun NoteCard(
    note: NoteEntity,
    overdue: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val dark = isSystemInDarkTheme()
    val status = runCatching { NoteStatus.valueOf(note.status) }.getOrDefault(NoteStatus.TODO)
    val background = StarColors.cardBackground(status, overdue, dark)
    val deadlineText = note.deadlineFields().displayText()
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = background),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        onClick = onClick,
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = note.title.ifBlank { "无标题" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onDelete != null) {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "更多操作", modifier = Modifier.size(20.dp))
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(
                                text = { Text("删除") },
                                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StarRow(stars = note.stars, starSize = 20)
                Spacer(Modifier.weight(1f))
                if (deadlineText != null) {
                    Text(
                        text = deadlineText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (overdue) StarColors.overdueDeadline(dark) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "创建时间：${LocalClock.formatSeconds(note.createdAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
    }
}

/** 回收站卡片：浅灰底、显示删除时间、不逾期高亮；提供恢复与彻底删除。 */
@Composable
fun TrashCard(
    note: NoteEntity,
    modifier: Modifier = Modifier,
    onRestore: () -> Unit,
    onAskPermanentDelete: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val deadlineText = note.deadlineFields().displayText()
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = StarColors.trashBackground(dark)),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
            Text(
                text = note.title.ifBlank { "无标题" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                StarRow(stars = note.stars, starSize = 20)
                Spacer(Modifier.weight(1f))
                if (deadlineText != null) {
                    Text(
                        text = deadlineText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "创建时间：${LocalClock.formatSeconds(note.createdAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "删除时间：${LocalClock.formatSeconds(note.deletedAt ?: note.createdAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onRestore) { Text("恢复") }
                TextButton(onClick = onAskPermanentDelete) { Text("彻底删除") }
            }
        }
    }
}

@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 当前手机本地日期时间，每秒刷新一次；回到前台时立即刷新。
 * 用于首页/回收站卡片逾期提示，不依赖后台任务或通知。
 */
@Composable
fun rememberLocalNow(): LocalDateTime {
    var now by remember { mutableStateOf(LocalClock.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalClock.now()
            val millis = now.nano / 1_000_000
            delay((1000 - millis).toLong().coerceIn(50L, 1000L))
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) now = LocalClock.now()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return now
}
