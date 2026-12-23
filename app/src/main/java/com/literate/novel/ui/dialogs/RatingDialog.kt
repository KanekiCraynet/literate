package com.literate.novel.ui.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.theme.*

@Composable
fun RatingDialog(
    novelTitle: String,
    onDismiss: () -> Unit,
    onSubmit: (stars: Float, content: String, isSpoiler: Boolean, progressTag: String?) -> Unit
) {
    var selectedRating by remember { mutableStateOf(5.0f) }
    var reviewText by remember { mutableStateOf("") }
    var isSpoiler by remember { mutableStateOf(false) }
    var progressTag by remember { mutableStateOf("") }

    var pacingRating by remember { mutableStateOf(5.0f) }
    var characterRating by remember { mutableStateOf(5.0f) }
    var worldBuildingRating by remember { mutableStateOf(5.0f) }
    var plotTwistRating by remember { mutableStateOf(5.0f) }

    val ratingLabel = when (selectedRating.toInt()) {
        5 -> "Mahakarya"
        4 -> "Sangat Bagus"
        3 -> "Menarik"
        2 -> "Kurang"
        else -> "Buruk"
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(10.dp),
            color = CardDark
        ) {
            Column(
                modifier = Modifier
                    .padding(22.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Tulis Ulasan",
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

                Spacer(modifier = Modifier.height(18.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (i in 1..5) {
                            val filled = selectedRating >= i
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.RadioButton
                                        selected = selectedRating == i.toFloat()
                                    }
                                    .clickable { selectedRating = i.toFloat() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (filled) LiterateIcons.StarRounded else LiterateIcons.StarBorder,
                                    contentDescription = "$i Bintang",
                                    tint = if (filled) GoldStar else Color(0xFF3F3F4E),
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "${String.format("%.1f", selectedRating)} · $ratingLabel",
                        color = GoldStar,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Surface(
                    color = InputBg,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AspectRatingRow(label = "Alur Cerita", rating = pacingRating, onRatingChange = { pacingRating = it })
                        AspectRatingRow(label = "Karakter", rating = characterRating, onRatingChange = { characterRating = it })
                        AspectRatingRow(label = "Dunia & Lore", rating = worldBuildingRating, onRatingChange = { worldBuildingRating = it })
                        AspectRatingRow(label = "Plot Twist", rating = plotTwistRating, onRatingChange = { plotTwistRating = it })
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = progressTag,
                    onValueChange = { progressTag = it },
                    placeholder = { Text("Progres baca", color = TextMuted, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = InputBg,
                        unfocusedContainerColor = InputBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = reviewText,
                    onValueChange = { reviewText = it },
                    placeholder = { Text("Ceritakan kesanmu membaca novel ini...", color = TextMuted, fontSize = 13.sp) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(105.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = InputBg,
                        unfocusedContainerColor = InputBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { isSpoiler = !isSpoiler },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isSpoiler,
                        onCheckedChange = { isSpoiler = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = MintPrimary,
                            checkmarkColor = BgDark,
                            uncheckedColor = TextMuted
                        )
                    )
                    Text(
                        text = "Tandai mengandung spoiler",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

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
                            if (reviewText.isNotBlank()) {
                                onSubmit(
                                    selectedRating,
                                    reviewText,
                                    isSpoiler,
                                    if (progressTag.isNotBlank()) progressTag else null
                                )
                                onDismiss()
                            }
                        },
                        enabled = reviewText.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MintPrimary,
                            contentColor = Color.Black,
                            disabledContainerColor = ButtonDarkBg,
                            disabledContentColor = TextMuted
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(text = "Kirim", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AspectRatingRow(
    label: String,
    rating: Float,
    onRatingChange: (Float) -> Unit
) {
    // Label above the stars so each star keeps a 48dp target:
    // side-by-side, five 48dp targets plus the label overflowed
    // the dialog, which is how the old 16dp unlabeled stars arose.
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, color = TextSecondary, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (step in 1..5) {
                val filled = rating >= step
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.RadioButton
                            selected = rating == step.toFloat()
                        }
                        .clickable { onRatingChange(step.toFloat()) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (filled) LiterateIcons.StarRounded else LiterateIcons.StarBorder,
                        contentDescription = "$step Bintang untuk $label",
                        tint = if (filled) GoldStar else Color(0xFF3F3F4E),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
