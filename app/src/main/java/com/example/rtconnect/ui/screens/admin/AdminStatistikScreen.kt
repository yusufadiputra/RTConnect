package com.example.rtconnect.ui.screens.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.rtconnect.data.repository.AppRepository
import com.example.rtconnect.ui.components.AdminTopAppBar
import com.example.rtconnect.ui.components.DynamicPeriodBarChart
import com.example.rtconnect.ui.components.EmptyStateView
import com.example.rtconnect.ui.components.PeriodFilterControl
import com.example.rtconnect.ui.components.StatCard
import com.example.rtconnect.ui.theme.*
import com.example.rtconnect.util.PeriodFilterHelper
import com.example.rtconnect.util.StatistikFilterState

@Composable
fun AdminStatistikScreen(
    onBackClick: () -> Unit = {},
    onNavigateToNotifikasi: () -> Unit = {}
) {
    val wargaList by AppRepository.wargaList.collectAsState()
    val tagihanList by AppRepository.tagihanList.collectAsState()
    val laporanList by AppRepository.laporanList.collectAsState()
    val peristiwaList by AppRepository.peristiwaList.collectAsState()
    val kunjunganList by AppRepository.kunjunganList.collectAsState()
    val isLoading by AppRepository.isLoading.collectAsState()

    val unreadNotifs = 0
    var filterState by remember { mutableStateOf(StatistikFilterState.defaultState()) }

    val syncedTagihan = remember(filterState, wargaList, tagihanList) {
        when (filterState.mode) {
            com.example.rtconnect.util.StatistikPeriodMode.TAHUNAN -> {
                (1..12).flatMap { m ->
                    AppRepository.getTagihanForPeriod(
                        bulan = m,
                        tahun = filterState.selectedYear,
                        periodeNama = "${PeriodFilterHelper.monthName(m)} ${filterState.selectedYear}",
                        wargaList = wargaList,
                        tagihanList = tagihanList
                    )
                }
            }
            else -> {
                AppRepository.getTagihanForPeriod(
                    bulan = filterState.selectedMonth,
                    tahun = filterState.selectedYear,
                    periodeNama = "${PeriodFilterHelper.monthName(filterState.selectedMonth)} ${filterState.selectedYear}",
                    wargaList = wargaList,
                    tagihanList = tagihanList
                )
            }
        }
    }

    val summary = remember(filterState, syncedTagihan, laporanList) {
        PeriodFilterHelper.computeFilteredStatistik(
            filter = filterState,
            tagihanList = syncedTagihan,
            laporanList = laporanList
        )
    }

    val totalKk = AppRepository.getTotalKepalaKeluarga(wargaList)
    val totalJiwa = AppRepository.getTotalJiwa(wargaList)
    val permanenCount = wargaList.count { it.tipeWarga == com.example.rtconnect.data.model.TipeWarga.PERMANEN }
    val nonPermanenCount = wargaList.count { it.tipeWarga == com.example.rtconnect.data.model.TipeWarga.NON_PERMANEN }
    val umkmCount = wargaList.count { it.isUmkm }

    Scaffold(
        topBar = {
            AdminTopAppBar(
                title = "Statistik Lingkungan",
                subtitle = "Ringkasan data RT 06",
                unreadNotifCount = unreadNotifs,
                showBack = true,
                onBackClick = onBackClick,
                onNotificationClick = onNavigateToNotifikasi
            )
        },
        containerColor = RTCanvas
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Statistik lingkungan",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    color = RTNavy,
                    fontSize = 22.sp
                )
            )
            Text(
                text = "Gambaran kependudukan, saldo iuran, dan catatan audit RT 06.",
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = RTMuted,
                    fontSize = 12.sp
                )
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Filter Periode Bersama (Harian / Bulanan / Tahunan / Kustom)
            PeriodFilterControl(
                filterState = filterState,
                onFilterChange = { filterState = it }
            )

            Spacer(modifier = Modifier.height(16.dp))

            // 4-Grid Key Metrics (100% Sinkron Database)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatCard(
                    title = "Kepatuhan iuran",
                    value = "${summary.kepatuhanPersen}%",
                    subtitle = "${summary.jumlahLunas} dari ${summary.totalTagihan} wajib iuran",
                    badgeText = "${summary.kepatuhanPersen}%",
                    badgeColor = RTMint,
                    badgeTextColor = RTTeal,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "Pemasukan iuran",
                    value = PeriodFilterHelper.formatRupiah(summary.totalPemasukan),
                    subtitle = "${summary.jumlahBelumBayar} belum bayar",
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatCard(
                    title = "Data Kependudukan",
                    value = "$totalKk KK • $totalJiwa Jiwa",
                    subtitle = "${wargaList.size} data warga tercatat",
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "Catatan & Kunjungan",
                    value = "${peristiwaList.size + kunjunganList.size} data",
                    subtitle = "${peristiwaList.size} peristiwa • ${kunjunganList.size} kunjungan",
                    badgeText = "AUDIT",
                    badgeColor = RTMint,
                    badgeTextColor = RTTeal,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Grafik Dinamis Sesuai Periode
            DynamicPeriodBarChart(
                title = summary.chartTitle,
                subtitle = summary.chartSubtitle,
                badgeText = summary.chartBadge,
                points = summary.chartPoints,
                isLoading = isLoading,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Komposisi Warga Terdaftar Card (100% sinkron dengan audit_warga)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, RTBorder, RoundedCornerShape(16.dp)),
                colors = CardDefaults.cardColors(containerColor = RTWhite),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "Komposisi warga terdaftar",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = RTNavy,
                            fontSize = 15.sp
                        )
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatusCountBox(count = "$permanenCount", label = "Permanen", bgColor = RTMint, textColor = RTTeal, modifier = Modifier.weight(1f))
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusCountBox(count = "$nonPermanenCount", label = "Non-Permanen", bgColor = RTWarning, textColor = RTAmber, modifier = Modifier.weight(1f))
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusCountBox(count = "$umkmCount", label = "UMKM", bgColor = RTCanvas, textColor = RTNavy, modifier = Modifier.weight(1f))
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Footnote
            Text(
                text = "Sumber data MySQL RT 06 • Periode: ${summary.periodLabel}",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = RTMuted,
                    fontSize = 11.sp
                ),
                modifier = Modifier.padding(bottom = 28.dp)
            )
        }
    }
}

@Composable
private fun CategoryProgressRow(
    category: String,
    count: Int,
    total: Int,
    barColor: Color
) {
    val progress = (count.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = category, style = MaterialTheme.typography.bodyMedium.copy(color = RTText, fontSize = 13.sp))
            Text(text = "$count", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold, color = RTNavy, fontSize = 13.sp))
        }
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(RTCanvas)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction = progress)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(barColor)
            )
        }
    }
}

@Composable
private fun StatusCountBox(
    count: String,
    label: String,
    bgColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = count,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    color = textColor,
                    fontSize = 22.sp
                )
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = textColor,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp
                )
            )
        }
    }
}
