package com.literate.novel.ui.components

import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.literate.novel.ui.theme.CardDark
import com.literate.novel.ui.theme.TextMuted
import com.literate.novel.ui.theme.TextPrimary
import kotlin.math.roundToInt

data class CollectionGridItem(
    val key: String,
    val title: String,
    val coverUrl: String,
    val fallbackTitle: String,
    val badgeText: String,
    val badgeColor: Color = Color.White,
    val payload: Any
)

@Composable
fun ManageCollectionToolbar(
    allSelected: Boolean,
    selectedCount: Int,
    onToggleSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .toggleable(
                    value = allSelected,
                    role = Role.Checkbox,
                    onValueChange = { onToggleSelectAll() }
                )
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(if (allSelected) Color.White else Color.Transparent)
                    .border(
                        width = 1.5.dp,
                        color = if (allSelected) Color.White else TextMuted,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (allSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Terpilih",
                        tint = Color.Black,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (allSelected) "Batal Pilih Semua" else "Pilih Semua",
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }

        val deleteColor = if (selectedCount > 0) Color(0xFFEF4444) else TextMuted
            var showDeleteConfirm by remember { mutableStateOf(false) }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .clickable(enabled = selectedCount > 0) { showDeleteConfirm = true }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Hapus",
                    tint = deleteColor,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Hapus ($selectedCount)",
                    color = deleteColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }

            if (showDeleteConfirm && selectedCount > 0) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    containerColor = Color(0xFF0E0E10),
                    titleContentColor = Color.White,
                    textContentColor = Color(0xFFB3B3B3),
                    shape = RoundedCornerShape(16.dp),
                    title = {
                        Text(
                            text = "Hapus $selectedCount Item?",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Text(
                            text = "Item yang dipilih akan dihapus dari daftar ini.",
                            color = Color(0xFFB3B3B3),
                            fontSize = 13.sp
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showDeleteConfirm = false
                                onDeleteSelected()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = Color.Black
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "Hapus",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showDeleteConfirm = false },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = Color.White
                            )
                        ) {
                            Text(
                                text = "Batal",
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp
                            )
                        }
                    }
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Tahan & geser untuk urutkan",
            color = TextMuted,
            fontSize = 11.sp
        )
    }
}

@Composable
fun ManageableCollectionGrid(
    itemMap: Map<String, CollectionGridItem>,
    orderKeys: SnapshotStateList<String>,
    orderedKeys: List<String>,
    isManaging: Boolean,
    selectedKeys: Set<String>,
    onToggleSelect: (String) -> Unit,
    onItemClick: (CollectionGridItem) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
    onPersistOrder: (List<String>) -> Unit
) {
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragFingerOffsetX by remember { mutableFloatStateOf(0f) }
    var dragFingerOffsetY by remember { mutableFloatStateOf(0f) }
    var dragOriginSlotX by remember { mutableFloatStateOf(0f) }
    var dragOriginSlotY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isManaging) {
        if (!isManaging && draggingKey != null) {
            draggingKey = null
            dragFingerOffsetX = 0f
            dragFingerOffsetY = 0f
            onDraggingChange(false)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val columns = 3
        val spacingDp = 8.dp
        val cardWidthDp = (maxWidth - spacingDp * (columns - 1)) / columns.toFloat()
        val coverHeightDp = cardWidthDp / 0.72f
        val cardTotalHeightDp = coverHeightDp + 44.dp
        val colStepPx = with(density) { (cardWidthDp + spacingDp).toPx() }
        val rowStepPx = with(density) { cardTotalHeightDp.toPx() }
        val rowCount = (orderedKeys.size + columns - 1) / columns
        val totalGridHeightDp = cardTotalHeightDp * rowCount

        val stableKeys = itemMap.keys.toList()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(totalGridHeightDp)
        ) {
            stableKeys.forEach { itemKey ->
                val itemObj = itemMap[itemKey]
                if (itemObj != null) {
                    key(itemKey) {
                        val slotIndex = orderedKeys.indexOf(itemKey).coerceAtLeast(0)
                        val isSelected = itemKey in selectedKeys
                        val isDragging = draggingKey == itemKey

                        val col = slotIndex % columns
                        val row = slotIndex / columns
                        val targetSlotX = (col * colStepPx).roundToInt()
                        val targetSlotY = (row * rowStepPx).roundToInt()

                        val animatedOffset by animateIntOffsetAsState(
                            targetValue = IntOffset(targetSlotX, targetSlotY),
                            animationSpec = tween(durationMillis = 180),
                            label = "gridSlot_$itemKey"
                        )

                        val currentOffset = if (isDragging) {
                            IntOffset(
                                (dragOriginSlotX + dragFingerOffsetX).roundToInt(),
                                (dragOriginSlotY + dragFingerOffsetY).roundToInt()
                            )
                        } else {
                            animatedOffset
                        }

                        Column(
                            modifier = Modifier
                                .width(cardWidthDp)
                                .offset { currentOffset }
                                .zIndex(if (isDragging) 10f else 0f)
                                .graphicsLayer {
                                    if (isDragging) {
                                        scaleX = 1.05f
                                        scaleY = 1.05f
                                    }
                                }
                                .pointerInput(itemKey) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            val currentOrder = orderKeys.filter { it in itemMap } +
                                                itemMap.keys.filter { it !in orderKeys }
                                            if (orderKeys.toList() != currentOrder) {
                                                orderKeys.clear()
                                                orderKeys.addAll(currentOrder)
                                            }
                                            val startIdx = orderKeys.indexOf(itemKey).coerceAtLeast(0)
                                            dragOriginSlotX = (startIdx % columns) * colStepPx
                                            dragOriginSlotY = (startIdx / columns) * rowStepPx
                                            dragFingerOffsetX = 0f
                                            dragFingerOffsetY = 0f
                                            draggingKey = itemKey
                                            onDraggingChange(true)
                                        },
                                        onDragEnd = {
                                            val finalOrder = orderKeys.toList()
                                            onPersistOrder(finalOrder)
                                            draggingKey = null
                                            dragFingerOffsetX = 0f
                                            dragFingerOffsetY = 0f
                                            onDraggingChange(false)
                                        },
                                        onDragCancel = {
                                            draggingKey = null
                                            dragFingerOffsetX = 0f
                                            dragFingerOffsetY = 0f
                                            onDraggingChange(false)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragFingerOffsetX += dragAmount.x
                                            dragFingerOffsetY += dragAmount.y

                                            val centerX = dragOriginSlotX + dragFingerOffsetX + colStepPx * 0.45f
                                            val centerY = dragOriginSlotY + dragFingerOffsetY + rowStepPx * 0.45f
                                            val targetCol = (centerX / colStepPx).toInt().coerceIn(0, columns - 1)
                                            val targetRow = (centerY / rowStepPx).toInt().coerceAtLeast(0)
                                            val targetIdx = (targetRow * columns + targetCol).coerceIn(0, (orderKeys.size - 1).coerceAtLeast(0))
                                            val curIdx = orderKeys.indexOf(itemKey)
                                            if (curIdx >= 0 && targetIdx != curIdx) {
                                                orderKeys.removeAt(curIdx)
                                                orderKeys.add(targetIdx, itemKey)
                                            }
                                        }
                                    )
                                }
                                .clickable {
                                    if (isManaging) {
                                        onToggleSelect(itemKey)
                                    } else {
                                        onItemClick(itemObj)
                                    }
                                }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.72f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CardDark)
                                    .then(
                                        if (isDragging || isSelected) {
                                            Modifier.border(
                                                width = 1.5.dp,
                                                color = Color.White,
                                                shape = RoundedCornerShape(8.dp)
                                            )
                                        } else Modifier
                                    )
                            ) {
                                NetworkImage(
                                    url = itemObj.coverUrl,
                                    contentDescription = itemObj.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                    fallbackTitle = itemObj.fallbackTitle
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(42.dp)
                                        .align(Alignment.BottomCenter)
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, Color(0xCC000000))
                                            )
                                        )
                                )
                                Text(
                                    text = itemObj.badgeText,
                                    color = itemObj.badgeColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(horizontal = 6.dp, vertical = 5.dp)
                                )

                                if (isManaging) {
                                    // 48dp touch target; the visible
                                    // badge stays 20dp in its corner.
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(48.dp)
                                            .semantics(mergeDescendants = true) {
                                                contentDescription =
                                                    "Pilih ${itemObj.title}"
                                            }
                                            .toggleable(
                                                value = isSelected,
                                                role = Role.Checkbox,
                                                onValueChange = {
                                                    onToggleSelect(itemKey)
                                                }
                                            ),
                                        contentAlignment = Alignment.TopEnd
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .padding(6.dp)
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(if (isSelected) Color.White else Color(0x88000000))
                                                .border(
                                                    width = 1.5.dp,
                                                    color = if (isSelected) Color.White else Color.White.copy(alpha = 0.8f),
                                                    shape = CircleShape
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = Color.Black,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(5.dp))
                            Text(
                                text = itemObj.title,
                                color = TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
