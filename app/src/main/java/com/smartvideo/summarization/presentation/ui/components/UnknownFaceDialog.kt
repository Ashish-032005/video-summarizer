package com.smartvideo.summarization.presentation.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File

/**
 * Dialog shown when the pipeline finds an unrecognised face.
 *
 *  - "Skip" labels the face as Unknown and continues; no DB write.
 *  - "Register" requires a name, saves the embedding, then continues.
 *
 * The pipeline is *suspended* until one of these buttons is pressed, so the
 * VLM only ever sees a fully-named annotated frame.
 */
@Composable
fun UnknownFaceDialog(
    faceThumbnailPath: String,
    onSkip: () -> Unit,
    onRegister: (name: String) -> Unit
) {
    var name by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text("Unknown face detected") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (faceThumbnailPath.isNotBlank()) {
                    AsyncImage(
                        model = File(faceThumbnailPath),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(120.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("Register this person? Enter a name and press Register, or Skip to label as Unknown.")
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Person name") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onRegister(name.trim()) }
            ) { Text("REGISTER") }
        },
        dismissButton = {
            TextButton(onClick = onSkip) { Text("SKIP") }
        }
    )
}
