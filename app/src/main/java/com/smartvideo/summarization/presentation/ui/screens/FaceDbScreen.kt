package com.smartvideo.summarization.presentation.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.smartvideo.summarization.presentation.viewmodel.MainViewModel

/**
 * Face Database management screen.
 *
 *  - Lists every registered person with their embedding count.
 *  - FAB to Add Face: name + 5–6 gallery images → enrolment use-case.
 *  - Cross icon per row to delete that person.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FaceDbScreen(viewModel: MainViewModel, navController: NavController) {
    val state by viewModel.faceDb.collectAsState()
    var confirmDeleteId by remember { mutableStateOf<Long?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Face Database (${state.people.size})") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text("Add Face") },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                onClick = { showAddDialog = true }
            )
        }
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            if (state.people.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No people registered yet.\nTap “Add Face” to enrol someone with 5–6 photos.",
                        color = Color.Gray
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.people, key = { it.id }) { person ->
                        ListItem(
                            headlineContent = {
                                Text(person.name, fontWeight = FontWeight.Medium)
                            },
                            supportingContent = {
                                Text(
                                    "${person.embeddingCount} embedding(s) • registered " +
                                        java.text.SimpleDateFormat(
                                            "yyyy-MM-dd HH:mm",
                                            java.util.Locale.getDefault()
                                        ).format(java.util.Date(person.createdAt)),
                                    color = Color.Gray
                                )
                            },
                            trailingContent = {
                                IconButton(onClick = { confirmDeleteId = person.id }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Delete",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        )
                        Divider()
                    }
                }
            }
        }
    }

    confirmDeleteId?.let { id ->
        val person = state.people.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { confirmDeleteId = null },
            title = { Text("Remove person?") },
            text = { Text("This deletes ${person?.name ?: "this person"} and all their embeddings.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.onDeletePerson(id); confirmDeleteId = null
                }) { Text("DELETE", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteId = null }) { Text("CANCEL") } }
        )
    }

    if (showAddDialog) {
        AddFaceDialog(
            onDismiss = { showAddDialog = false },
            onSubmit = { name, uris ->
                viewModel.onAddFaceFromGallery(name, uris)
                showAddDialog = false
            }
        )
    }
}

/**
 * Add-face dialog: name + multi-image picker (5–6 photos recommended).
 */
@Composable
private fun AddFaceDialog(
    onDismiss: () -> Unit,
    onSubmit: (name: String, uris: List<Uri>) -> Unit
) {
    var name by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<Uri>() }

    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris -> selected.addAll(uris) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a face") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Person name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Pick 5–6 photos showing the face from different angles / lighting.",
                    color = Color.Gray
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickImages.launch("image/*") }) {
                        Text("Select images")
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("${selected.size} selected")
                }
                if (selected.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    LazyRow {
                        itemsIndexed(selected) { idx, uri ->
                            Box(Modifier.padding(end = 6.dp)) {
                                AsyncImage(
                                    model = uri,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                )
                                IconButton(
                                    onClick = { selected.removeAt(idx) },
                                    modifier = Modifier
                                        .size(20.dp)
                                        .align(Alignment.TopEnd)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Remove",
                                        tint = Color.Red
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && selected.isNotEmpty(),
                onClick = { onSubmit(name.trim(), selected.toList()) }
            ) { Text("SAVE") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCEL") }
        }
    )
}
