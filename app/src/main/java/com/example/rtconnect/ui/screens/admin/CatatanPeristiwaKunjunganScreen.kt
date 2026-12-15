package com.example.rtconnect.ui.screens.admin

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.example.rtconnect.data.model.KunjunganRT
import com.example.rtconnect.data.model.PeristiwaRT
import com.example.rtconnect.data.repository.AppRepository
import com.example.rtconnect.ui.components.AdminTopAppBar
import com.example.rtconnect.ui.components.EmptyStateView
import com.example.rtconnect.ui.theme.*
import java.time.LocalDate

@Composable
fun CatatanPeristiwaKunjunganScreen() {
    val peristiwaList by AppRepository.peristiwaList.collectAsState()
    val kunjunganList by AppRepository.kunjunganList.collectAsState()

    var selectedTab by remember { mutableStateOf(0) } // 0 = Peristiwa Lampau, 1 = Kunjungan RT
    var showAddDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            AdminTopAppBar(
                title = "Catatan & Audit RT 06",
                subtitle = "Peristiwa masa lampau & kunjungan RT",
                showBack = false
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddDialog = true },
                containerColor = RTNavy,
                contentColor = RTWhite,
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(modifier = Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(imageVector = Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (selectedTab == 0) "Catat Peristiwa" else "Catat Kunjungan",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
        },
        containerColor = RTCanvas
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Sub-tab switcher
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilterChip(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    label = { Text("Peristiwa Lampau (${peristiwaList.size})") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Kunjungan RT (${kunjunganList.size})") },
                    modifier = Modifier.weight(1f)
                )
            }

            if (selectedTab == 0) {
                if (peristiwaList.isEmpty()) {
                    EmptyStateView(
                        title = "Belum Ada Catatan Peristiwa",
                        message = "Catat peristiwa penting masa lampau beserta tanggal dan foto dokumentasi.",
                        icon = Icons.Outlined.HistoryEdu
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(peristiwaList, key = { it.id }) { item ->
                            CatatanCard(
                                title = item.judul,
                                date = item.tanggal,
                                description = item.deskripsi,
                                fotoUri = item.fotoUri,
                                badge = "PERISTIWA"
                            )
                        }
                        item { Spacer(modifier = Modifier.height(72.dp)) }
                    }
                }
            } else {
                if (kunjunganList.isEmpty()) {
                    EmptyStateView(
                        title = "Belum Ada Catatan Kunjungan",
                        message = "Catat kunjungan tamu/instansi ke RT 06 beserta tanggal dan foto opsional.",
                        icon = Icons.Outlined.Groups
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(kunjunganList, key = { it.id }) { item ->
                            CatatanCard(
                                title = item.namaTamu,
                                date = item.tanggal,
                                description = item.keperluan,
                                fotoUri = item.fotoUri,
                                badge = "KUNJUNGAN RT"
                            )
                        }
                        item { Spacer(modifier = Modifier.height(72.dp)) }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddCatatanDialog(
            isPeristiwa = selectedTab == 0,
            onDismiss = { showAddDialog = false },
            onSavePeristiwa = { judul, tanggal, deskripsi, fotoUri ->
                AppRepository.addPeristiwa(
                    PeristiwaRT(
                        judul = judul,
                        tanggal = tanggal,
                        deskripsi = deskripsi,
                        fotoUri = fotoUri
                    )
                )
                showAddDialog = false
            },
            onSaveKunjungan = { namaTamu, tanggal, keperluan, fotoUri ->
                AppRepository.addKunjungan(
                    KunjunganRT(
                        namaTamu = namaTamu,
                        tanggal = tanggal,
                        keperluan = keperluan,
                        fotoUri = fotoUri
                    )
                )
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun CatatanCard(
    title: String,
    date: String,
    description: String,
    fotoUri: String?,
    badge: String
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, RTBorder, RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = RTWhite)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(RTMint)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(text = badge, style = MaterialTheme.typography.labelSmall.copy(color = RTTeal, fontWeight = FontWeight.Bold, fontSize = 10.sp))
                }
                Text(text = date, style = MaterialTheme.typography.bodySmall.copy(color = RTMuted, fontSize = 12.sp))
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(text = title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = RTText, fontSize = 16.sp))
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = description, style = MaterialTheme.typography.bodyMedium.copy(color = RTMuted, fontSize = 13.sp))

            if (!fotoUri.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                com.example.rtconnect.util.DatabaseImage(
                    dataOrUri = fotoUri,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }
        }
    }
}

@Composable
private fun AddCatatanDialog(
    isPeristiwa: Boolean,
    onDismiss: () -> Unit,
    onSavePeristiwa: (String, String, String, String?) -> Unit,
    onSaveKunjungan: (String, String, String, String?) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var title by remember { mutableStateOf("") }
    var tanggal by remember { mutableStateOf(LocalDate.now().toString()) }
    var desc by remember { mutableStateOf("") }
    var selectedFotoUri by remember { mutableStateOf<Uri?>(null) }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        selectedFotoUri = uri
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp)),
            colors = CardDefaults.cardColors(containerColor = RTWhite)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = if (isPeristiwa) "Catat Peristiwa Masa Lampau" else "Catat Kunjungan RT",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = RTNavy, fontSize = 17.sp)
                )
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = if (isPeristiwa) "Judul Peristiwa *" else "Nama Tamu / Instansi *",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = RTText)
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = { Text(if (isPeristiwa) "Contoh: Kerja Bakti Banjir 2024" else "Contoh: Tim Mahasiswa / Kelurahan", color = RTMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text(text = "Tanggal *", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = RTText))
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = tanggal,
                    onValueChange = { tanggal = it },
                    placeholder = { Text("YYYY-MM-DD", color = RTMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = if (isPeristiwa) "Keterangan Peristiwa *" else "Keperluan / Catatan Kunjungan *",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = RTText)
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    placeholder = { Text("Tuliskan detail catatan...", color = RTMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    minLines = 3
                )

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { galleryLauncher.launch("image/*") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(imageVector = Icons.Outlined.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = if (selectedFotoUri == null) "Pilih Foto (Opsional)" else "Ganti Foto Terpilih")
                }

                if (selectedFotoUri != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    AsyncImage(
                        model = selectedFotoUri,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Batal", color = RTMuted) }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (title.isNotBlank() && desc.isNotBlank()) {
                                val fotoStr = selectedFotoUri?.let {
                                    com.example.rtconnect.util.ImageBase64Helper.uriToBase64DataUrl(context, it)
                                        ?: it.toString()
                                }
                                if (isPeristiwa) {
                                    onSavePeristiwa(title.trim(), tanggal.trim(), desc.trim(), fotoStr)
                                } else {
                                    onSaveKunjungan(title.trim(), tanggal.trim(), desc.trim(), fotoStr)
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RTNavy, contentColor = RTWhite),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Simpan", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

