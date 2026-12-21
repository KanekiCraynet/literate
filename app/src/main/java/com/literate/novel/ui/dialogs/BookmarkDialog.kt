package com.literate.novel.ui.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.literate.novel.data.BookshelfType
import com.literate.novel.ui.theme.*

@Composable
fun BookmarkDialog(
    novelTitle: String,
    currentShelf: BookshelfType?,
    onDismiss: () -> Unit,
    onSelectShelf: (BookshelfType?) -> Unit
) {
    var selectedShelf by remember { mutableStateOf(currentShelf) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = CardDark
        ) {
            Column(modifier = Modifier.padding(22.dp)) {
                Text(
                    text = "Simpan ke Rak Buku",
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = novelTitle,
                    color = TextSecondary,
                    fontSize = 12.sp
                )

                Spacer(modifier = Modifier.height(16.dp))

                val shelves = listOf(
                    BookshelfType.WANT_TO_READ to "Disimpan",
                    BookshelfType.READ to "Selesai Dibaca",
                    BookshelfType.DNF to "Berhenti Membaca"
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    shelves.forEach { (shelf, label) ->
                        val isSelected = selectedShelf == shelf
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedShelf = if (isSelected) null else shelf },
                            color = if (isSelected) MintPrimary.copy(alpha = 0.14f) else InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) MintPrimary else TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Terpilih",
                                        tint = MintPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        Text(text = "Batal", color = TextSecondary, fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            onSelectShelf(selectedShelf)
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MintPrimary,
                            contentColor = Color.Black
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(text = "Simpan", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
