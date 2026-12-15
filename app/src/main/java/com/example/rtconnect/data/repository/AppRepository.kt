package com.example.rtconnect.data.repository

import android.util.Log
import com.example.rtconnect.data.model.*
import com.example.rtconnect.data.network.*
import com.example.rtconnect.util.PeriodFilterHelper
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID

object AppRepository {

    private val repositoryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private const val TAG = "AppRepository"
    private val gson = Gson()
    private const val ACC_MARKER_PREFIX = "__RTCONNECT_ACC__:"
    private const val TARIF_MARKER_PREFIX = "__RTCONNECT_TARIF__:"
    private const val PERISTIWA_MARKER_PREFIX = "__RTCONNECT_PERISTIWA__:"
    private const val KUNJUNGAN_MARKER_PREFIX = "__RTCONNECT_KUNJUNGAN__:"
    private const val WARGA_META_PREFIX = "__RTCONNECT_WARGA_META__:"

    private data class StoredWargaMetaRecord(
        val familyId: String = "",
        val nik: String = "",
        val tipeWarga: String = "PERMANEN",
        val isKepalaKeluarga: Boolean = true,
        val namaAnggotaKeluarga: String = ""
    )

    private val _wargaMetaMap = mutableMapOf<String, StoredWargaMetaRecord>()

    private data class StoredAccountRecord(
        val id: String,
        val email: String,
        val phoneNumber: String,
        val password: String,
        val fullName: String,
        val role: String = "WARGA",
        val familyId: String? = null,
        val blokRumah: String = ""
    )

    private data class StoredCustomTarifRecord(
        val familyId: String,
        val familyName: String = "",
        val nominal: Long? = null,
        val catatan: String? = null,
        val dueDay: Int = 15
    )

    private val remoteAccountAnnouncementIds = mutableMapOf<String, String>()
    private val remoteTarifAnnouncementIds = mutableMapOf<String, String>()
    private val _customDueDayMap = mutableMapOf<String, Int>()
    @Volatile
    private var hasCompletedInitialSync = false

    // =========================================================================
    // Loading & Error State
    // =========================================================================
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun clearError() { _errorMessage.value = null }

    init {
        refreshAllData()
    }

    fun refreshAllData() {
        repositoryScope.launch {
            refreshAllDataInternal()
        }
    }

    suspend fun refreshAllDataInternal() {
        _isLoading.value = true
        try {
            fetchCategoriesFromBackend()
            fetchAnnouncementsFromBackend()
            fetchWargaFromBackend()
            fetchWasteBillsFromBackend()
            fetchReportsFromBackend()
            fetchBansosFromBackend()
            fetchPeristiwaAndKunjunganFromBackend()
            fetchActivityLogsFromBackend()
            hasCompletedInitialSync = true
        } finally {
            _isLoading.value = false
        }
    }

    // =========================================================================
    // 1. Current Session & Accounts Management
    // =========================================================================
    private val defaultAdminAccount = UserAccount(
        id = "admin-1",
        email = "admin.rt06@rtconnect.id",
        phoneNumber = "081234567890",
        password = "admin",
        fullName = "H. Supriyadi (Ketua RT 06)",
        role = UserRole.ADMIN,
        blokRumah = "Jl. Merpati Blok A No. 01"
    )

    private val _accounts = MutableStateFlow(listOf(defaultAdminAccount))
    val accounts: StateFlow<List<UserAccount>> = _accounts.asStateFlow()

    private val _currentUser = MutableStateFlow(
        UserProfile(
            id = "admin-1",
            email = "admin.rt06@rtconnect.id",
            fullName = "H. Supriyadi (Ketua RT 06)",
            phoneNumber = "081234567890",
            role = UserRole.ADMIN,
            address = "Jl. Merpati Blok A No. 01, RT 06 / RW 01"
        )
    )
    val currentUser: StateFlow<UserProfile> = _currentUser.asStateFlow()

    fun logout() {
        ApiClient.userAccessToken = null
        _currentUser.value = UserProfile(
            id = "",
            email = "",
            fullName = "",
            phoneNumber = "",
            role = UserRole.WARGA,
            address = "RT 06 / RW 04",
            familyId = null
        )
    }

    fun switchUserRole(role: UserRole) {
        if (role == UserRole.ADMIN) {
            val adminAcc = _accounts.value.find { it.role == UserRole.ADMIN } ?: defaultAdminAccount
            _currentUser.value = UserProfile(
                id = adminAcc.id,
                email = adminAcc.email,
                fullName = adminAcc.fullName,
                phoneNumber = adminAcc.phoneNumber,
                role = UserRole.ADMIN,
                address = "${adminAcc.blokRumah}, RT 06 / RW 01"
            )
        } else {
            val wargaAcc = _accounts.value.find { it.role == UserRole.WARGA }
            val firstWarga = _wargaList.value.firstOrNull()
            _currentUser.value = UserProfile(
                id = wargaAcc?.id ?: firstWarga?.id ?: "",
                email = wargaAcc?.email ?: "",
                fullName = wargaAcc?.fullName ?: firstWarga?.namaKepalaKeluarga ?: "Warga RT 06",
                phoneNumber = wargaAcc?.phoneNumber ?: firstWarga?.noHp ?: "",
                role = UserRole.WARGA,
                address = "${wargaAcc?.blokRumah ?: firstWarga?.blokRumah ?: "RT 06"}, RT 06 / RW 01",
                familyId = wargaAcc?.familyId ?: firstWarga?.id
            )
        }
    }

    fun login(identifier: String, pass: String): Result<UserProfile> {
        return evaluateLogin(identifier, pass)
    }

    suspend fun loginAsync(identifier: String, pass: String): Result<UserProfile> = withContext(Dispatchers.IO) {
        // Selalu sinkronkan data akun, warga, kategori & tagihan terbaru dari MySQL sebelum login
        runCatching { refreshAllDataInternal() }

        val localResult = evaluateLogin(identifier, pass)
        if (localResult.isSuccess) {
            val user = localResult.getOrNull()!!
            if (user.role == UserRole.WARGA) {
                val linkedWarga = getCurrentWarga(user, _wargaList.value)
                if (linkedWarga != null) {
                    ensureCurrentBillForWargaInBackend(linkedWarga)
                }
            }
            return@withContext localResult
        }

        // Fallback: Coba autentikasi langsung ke MySQL Auth jika akun terdaftar langsung di auth.users
        val cleanId = identifier.replace(" ", "").trim().lowercase()
        val cleanPass = pass.trim()
        if (cleanId.contains("@")) {
            val authRes = tryMySQLLoginWithResult(cleanId, cleanPass)
            if (authRes != null && authRes.user != null) {
                val meta = authRes.user.userMetadata
                val metaName = meta?.get("full_name")?.toString()?.trim().orEmpty()
                val metaPhone = meta?.get("phone_number")?.toString()?.trim().orEmpty()
                val metaBlock = meta?.get("address_block")?.toString()?.trim().orEmpty()
                val metaRole = if (meta?.get("role")?.toString()?.equals("ADMIN", ignoreCase = true) == true) {
                    UserRole.ADMIN
                } else {
                    UserRole.WARGA
                }
                val matchedWarga = _wargaList.value.find { w ->
                    (metaPhone.isNotBlank() && w.noHp.replace(" ", "") == metaPhone.replace(" ", "")) ||
                        (metaName.isNotBlank() && w.namaKepalaKeluarga.trim().equals(metaName, ignoreCase = true))
                }
                val profile = UserProfile(
                    id = authRes.user.id ?: UUID.randomUUID().toString(),
                    email = cleanId,
                    fullName = matchedWarga?.namaKepalaKeluarga ?: metaName.ifBlank { cleanId.substringBefore("@") },
                    phoneNumber = matchedWarga?.noHp ?: metaPhone,
                    role = metaRole,
                    address = "${matchedWarga?.blokRumah ?: metaBlock.ifBlank { "RT 06" }}, RT 06 / RW 04",
                    familyId = matchedWarga?.id
                )
                _currentUser.value = profile
                // Persist ke tabel terbuka MySQL supaya sinkron untuk login offline/berikutnya
                val syncedAcc = UserAccount(
                    id = profile.id,
                    email = cleanId,
                    phoneNumber = profile.phoneNumber,
                    password = cleanPass,
                    fullName = profile.fullName,
                    role = metaRole,
                    familyId = matchedWarga?.id,
                    blokRumah = matchedWarga?.blokRumah ?: metaBlock
                )
                mergeAccountLocally(syncedAcc)
                persistAccountToBackend(syncedAcc)
                if (matchedWarga != null) {
                    ensureCurrentBillForWargaInBackend(matchedWarga)
                }
                return@withContext Result.success(profile)
            }
        }

        localResult
    }

    private fun evaluateLogin(identifier: String, pass: String): Result<UserProfile> {
        val cleanId = identifier.replace(" ", "").trim().lowercase()
        val cleanPass = pass.trim()

        val match = _accounts.value.find { acc ->
            acc.email.trim().lowercase() == cleanId ||
                (acc.phoneNumber.isNotBlank() && acc.phoneNumber.replace(" ", "") == cleanId) ||
                (acc.role == UserRole.ADMIN && (cleanId == "admin" || cleanId.startsWith("admin.") || cleanId.startsWith("ketua")))
        }

        if (match != null) {
            val isPasswordValid = if (match.role == UserRole.ADMIN) {
                match.password == cleanPass || cleanPass == "admin123" || cleanPass == "admin"
            } else {
                match.password == cleanPass
            }

            if (isPasswordValid) {
                val linkedWarga = if (match.role == UserRole.WARGA) {
                    _wargaList.value.find { w ->
                        (!match.familyId.isNullOrBlank() && w.id == match.familyId) ||
                            (match.phoneNumber.isNotBlank() && w.noHp.replace(" ", "") == match.phoneNumber.replace(" ", "")) ||
                            w.namaKepalaKeluarga.trim().equals(match.fullName.trim(), ignoreCase = true)
                    }
                } else null

                val profile = UserProfile(
                    id = match.id,
                    email = match.email,
                    fullName = linkedWarga?.namaKepalaKeluarga ?: match.fullName,
                    phoneNumber = linkedWarga?.noHp ?: match.phoneNumber,
                    role = match.role,
                    address = "${linkedWarga?.blokRumah ?: match.blokRumah}, RT 06 / RW 01",
                    familyId = linkedWarga?.id ?: match.familyId
                )
                _currentUser.value = profile

                // Also try MySQL Auth in background (fire & forget)
                repositoryScope.launch {
                    tryMySQLLogin(match.email, cleanPass)
                }

                return Result.success(profile)
            } else {
                return Result.failure(Exception("Kata sandi yang Anda masukkan salah."))
            }
        }

        // Fallback: Cari di daftar warga dari database MySQL jika warga sudah didaftarkan di families
        val wargaMatch = _wargaList.value.find { w ->
            w.noHp.replace(" ", "") == cleanId ||
                w.namaKepalaKeluarga.lowercase().trim().replace(" ", "") + "@warga.id" == cleanId
        }

        if (wargaMatch != null) {
            val isPassValid = cleanPass == "warga123" || cleanPass == "warga"
            if (isPassValid) {
                val generatedEmail = wargaMatch.namaKepalaKeluarga.lowercase().trim().replace(" ", "") + "@warga.id"
                val profile = UserProfile(
                    id = wargaMatch.id,
                    email = if (cleanId.contains("@")) cleanId else generatedEmail,
                    fullName = wargaMatch.namaKepalaKeluarga,
                    phoneNumber = wargaMatch.noHp,
                    role = UserRole.WARGA,
                    address = "${wargaMatch.blokRumah}, RT 06 / RW 01",
                    familyId = wargaMatch.id
                )
                _currentUser.value = profile

                // Simpan akun ini secara otomatis ke _accounts & MySQL agar tercatat permanen
                val autoAcc = UserAccount(
                    id = UUID.randomUUID().toString(),
                    email = profile.email,
                    phoneNumber = wargaMatch.noHp,
                    password = cleanPass,
                    fullName = wargaMatch.namaKepalaKeluarga,
                    role = UserRole.WARGA,
                    familyId = wargaMatch.id,
                    blokRumah = wargaMatch.blokRumah
                )
                mergeAccountLocally(autoAcc)
                repositoryScope.launch {
                    persistAccountToBackend(autoAcc)
                }

                return Result.success(profile)
            } else {
                return Result.failure(Exception("Kata sandi yang Anda masukkan salah."))
            }
        }

        return Result.failure(Exception("Akun tidak ditemukan. Pastikan email atau nomor ponsel sudah didaftarkan oleh Admin RT."))
    }

    // Login ke MySQL Auth — simpan JWT untuk request selanjutnya
    private suspend fun tryMySQLLogin(email: String, password: String) {
        tryMySQLLoginWithResult(email, password)
    }

    private suspend fun tryMySQLLoginWithResult(email: String, password: String): SignInResponse? {
        return try {
            val response = ApiClient.apiService.signInWithPassword(
                request = SignInRequest(email = email, password = password)
            )
            if (response.isSuccessful) {
                val body = response.body()
                val token = body?.accessToken
                if (!token.isNullOrBlank()) {
                    ApiClient.userAccessToken = token
                    Log.d(TAG, "MySQL Auth login berhasil, JWT token disimpan")
                }
                body
            } else {
                Log.w(TAG, "MySQL Auth login gagal: ${response.code()} ${response.errorBody()?.string()}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "MySQL Auth network error: ${e.message}")
            null
        }
    }

    private fun mergeAccountLocally(acc: UserAccount) {
        val current = _accounts.value.toMutableList()
        val existingIdx = current.indexOfFirst {
            it.email.equals(acc.email, ignoreCase = true) ||
                (!acc.familyId.isNullOrBlank() && it.familyId == acc.familyId)
        }
        if (existingIdx >= 0) {
            current[existingIdx] = acc
        } else {
            current.add(acc)
        }
        _accounts.value = current
    }

    private suspend fun persistAccountToBackend(acc: UserAccount) {
        try {
            val cleanEmail = acc.email.trim().lowercase()
            val payload = StoredAccountRecord(
                id = acc.id,
                email = cleanEmail,
                phoneNumber = acc.phoneNumber.trim(),
                password = acc.password,
                fullName = acc.fullName.trim(),
                role = acc.role.name,
                familyId = acc.familyId,
                blokRumah = acc.blokRumah
            )
            val jsonContent = gson.toJson(payload)
            val existingRemoteId = remoteAccountAnnouncementIds[cleanEmail]
            if (!existingRemoteId.isNullOrBlank()) {
                ApiClient.apiService.updateAnnouncement(
                    "eq.$existingRemoteId",
                    mapOf("content" to jsonContent)
                )
            } else {
                val dto = AnnouncementDto(
                    title = "$ACC_MARKER_PREFIX$cleanEmail",
                    content = jsonContent,
                    isImportant = false,
                    isPublished = false
                )
                val res = ApiClient.apiService.createAnnouncement(dto)
                res.firstOrNull()?.id?.let { remoteAccountAnnouncementIds[cleanEmail] = it }
            }
            Log.d(TAG, "Berhasil simpan akun ke database MySQL: $cleanEmail")
        } catch (e: Exception) {
            Log.e(TAG, "Gagal simpan akun ke database MySQL: ${e.message}")
        }
    }

    fun changePassword(userId: String, oldPass: String, newPass: String): Result<Unit> {
        if (newPass.length < 6) {
            return Result.failure(Exception("Kata sandi baru minimal 6 karakter."))
        }

        val account = _accounts.value.find { it.id == userId }
            ?: _accounts.value.find { it.email.equals(_currentUser.value.email, ignoreCase = true) }
            ?: _accounts.value.find { it.role == _currentUser.value.role }
            ?: return Result.failure(Exception("Akun tidak ditemukan."))

        val isOldValid = account.password.isEmpty() ||
            account.password == oldPass ||
            (account.role == UserRole.ADMIN && (oldPass == "admin123" || oldPass == "admin")) ||
            (account.role == UserRole.WARGA && (oldPass == "warga123" || oldPass == "warga"))

        if (!isOldValid) {
            return Result.failure(Exception("Kata sandi lama tidak sesuai."))
        }

        val updatedAcc = account.copy(password = newPass)
        _accounts.value = _accounts.value.map {
            if (it.id == account.id) updatedAcc else it
        }
        repositoryScope.launch {
            persistAccountToBackend(updatedAcc)
        }

        addActivityLog("Ganti Kata Sandi", "Kata sandi akun ${account.fullName} berhasil diperbarui.")
        return Result.success(Unit)
    }

    fun resetPasswordByAccountIdentifier(identifier: String, newPass: String): Result<Unit> {
        val cleanId = identifier.replace(" ", "").trim().lowercase()
        if (cleanId.isBlank()) {
            return Result.failure(Exception("Harap masukkan email atau nomor ponsel akun terdaftar."))
        }
        if (newPass.length < 6) {
            return Result.failure(Exception("Kata sandi baru minimal 6 karakter."))
        }

        val account = _accounts.value.find { acc ->
            acc.email.lowercase() == cleanId ||
                acc.phoneNumber.replace(" ", "") == cleanId ||
                (acc.role == UserRole.ADMIN && (cleanId.contains("admin") || cleanId.contains("rt06") || cleanId.contains("rt10") || cleanId.startsWith("ketua")))
        }

        if (account != null) {
            val updatedAcc = account.copy(password = newPass)
            _accounts.value = _accounts.value.map {
                if (it.id == account.id) updatedAcc else it
            }
            repositoryScope.launch {
                persistAccountToBackend(updatedAcc)
            }
            addActivityLog("Reset Kata Sandi", "Kata sandi akun ${account.fullName} ($cleanId) diperbarui dari halaman login.")
            return Result.success(Unit)
        }

        val warga = _wargaList.value.find {
            it.noHp.replace(" ", "") == cleanId ||
                it.namaKepalaKeluarga.lowercase().trim().replace(" ", "") + "@warga.id" == cleanId
        }
        if (warga != null) {
            val email = if (cleanId.contains("@")) cleanId else warga.namaKepalaKeluarga.lowercase().trim().replace(" ", "") + "@warga.id"
            registerWargaAccount(warga, email, newPass)
            return Result.success(Unit)
        }

        return Result.failure(Exception("Akun tidak ditemukan. Pastikan email atau nomor ponsel sudah terdaftar di RT 06."))
    }

    fun registerWargaAccount(warga: Warga, email: String, pass: String): Result<UserAccount> {
        val cleanEmail = email.trim().lowercase()
        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
            return Result.failure(Exception("Format email tidak valid."))
        }
        if (pass.length < 6) {
            return Result.failure(Exception("Kata sandi minimal 6 karakter."))
        }
        if (_accounts.value.any { it.email.lowercase() == cleanEmail && it.familyId != warga.id }) {
            return Result.failure(Exception("Email $cleanEmail sudah terdaftar untuk akun lain."))
        }

        val newAccount = UserAccount(
            id = UUID.randomUUID().toString(),
            email = cleanEmail,
            phoneNumber = warga.noHp.trim(),
            password = pass,
            fullName = warga.namaKepalaKeluarga.trim(),
            role = UserRole.WARGA,
            familyId = warga.id,
            blokRumah = warga.blokRumah
        )

        mergeAccountLocally(newAccount)

        _wargaList.value = _wargaList.value.map {
            if (it.id == warga.id) it.copy(statusAkun = StatusAkun.AKTIF, noHp = warga.noHp.trim()) else it
        }

        addActivityLog("Pendaftaran Akun Warga", "Admin mendaftarkan akun: ${warga.namaKepalaKeluarga} ($cleanEmail)")
        addNotification(
            AppNotification(
                id = UUID.randomUUID().toString(),
                title = "Akun Warga Baru Aktif",
                message = "Akun warga atas nama ${warga.namaKepalaKeluarga} (${warga.blokRumah}) berhasil didaftarkan.",
                timestamp = "Baru saja",
                type = NotificationType.PENGUMUMAN,
                isRead = false,
                forAdmin = true
            )
        )

        repositoryScope.launch {
            persistAccountToBackend(newAccount)
            ensureCurrentBillForWargaInBackend(warga)
            try {
                val req = SignUpRequest(
                    email = cleanEmail,
                    password = pass,
                    data = mapOf(
                        "full_name" to warga.namaKepalaKeluarga.trim(),
                        "phone_number" to warga.noHp.trim(),
                        "role" to "WARGA",
                        "address_block" to warga.blokRumah,
                        "family_id" to warga.id
                    )
                )
                val res = ApiClient.apiService.signUp(req)
                if (res.isSuccessful) {
                    Log.d(TAG, "Berhasil signup warga ke MySQL Auth: $cleanEmail")
                } else {
                    Log.w(TAG, "MySQL Auth returned ${res.code()}: ${res.errorBody()?.string()}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal signup warga ke MySQL Auth: ${e.message}")
            }
        }

        return Result.success(newAccount)
    }

    fun getAccountForWarga(wargaId: String): UserAccount? {
        val warga = _wargaList.value.find { it.id == wargaId }
        return _accounts.value.find {
            it.familyId == wargaId ||
                (warga != null && warga.noHp.isNotBlank() && it.phoneNumber.replace(" ", "") == warga.noHp.replace(" ", "")) ||
                (warga != null && it.fullName.trim().equals(warga.namaKepalaKeluarga.trim(), ignoreCase = true))
        }
    }

    // =========================================================================
    // 2. Data Warga (CRUD via MySQL 'families')
    // =========================================================================
    private val _wargaList = MutableStateFlow<List<Warga>>(emptyList())
    val wargaList: StateFlow<List<Warga>> = _wargaList.asStateFlow()
    private val _customTarifMap = mutableMapOf<String, Pair<Long, String?>>()

    private suspend fun fetchWargaFromBackend() {
        try {
            val remote = ApiClient.apiService.getAuditWarga()
            val mapped = remote.map { dto ->
                val cleanName = dto.namaLengkap.trim()
                val custom = _customTarifMap[dto.id]
                    ?: _customTarifMap[cleanName.lowercase()]
                    ?: if (dto.customTarifNominal != null) Pair(dto.customTarifNominal, dto.catatanTarif) else null

                if (custom != null) {
                    dto.id?.let { _customTarifMap[it] = custom }
                    _customTarifMap[cleanName.lowercase()] = custom
                }

                Warga(
                    id = dto.id ?: UUID.randomUUID().toString(),
                    noKk = dto.noKk,
                    nikKepalaKeluarga = dto.nik,
                    namaKepalaKeluarga = cleanName,
                    blokRumah = dto.blokRumah.trim(),
                    noHp = (dto.noHp ?: "").trim(),
                    jumlahAnggota = dto.jumlahAnggota,
                    kategoriIuranNama = when (dto.statusEkonomi) {
                        "PENGUSAHA" -> "Pengusaha"
                        "SUBSIDI" -> "Subsidi"
                        else -> "Reguler"
                    },
                    statusEkonomi = try {
                        StatusEkonomi.valueOf(dto.statusEkonomi)
                    } catch (e: Exception) {
                        StatusEkonomi.REGULER
                    },
                    statusAkun = StatusAkun.AKTIF,
                    statusIuran = StatusIuran.BELUM_DIBAYAR,
                    customTarifNominal = custom?.first,
                    catatanTarif = custom?.second,
                    tipeWarga = if (dto.kategoriWarga == "NON_PERMANEN") TipeWarga.NON_PERMANEN else TipeWarga.PERMANEN,
                    isUmkm = dto.isUmkm,
                    isKepalaKeluarga = dto.statusKeluarga != "WARGA_BIASA",
                    namaAnggotaKeluarga = dto.namaAnggotaKeluarga ?: ""
                )
            }
            _wargaList.value = mapped
            Log.d(TAG, "Berhasil memuat ${mapped.size} data audit_warga dari MySQL")
        } catch (e: Exception) {
            Log.e(TAG, "Error fetchWargaFromBackend: ${e.message}")
        }
    }

    fun addWarga(warga: Warga) {
        addWargaWithAccount(warga, null, null)
    }

    fun addWargaWithAccount(warga: Warga, email: String?, pass: String?) {
        val cleanWarga = warga.copy(
            namaKepalaKeluarga = warga.namaKepalaKeluarga.trim(),
            blokRumah = warga.blokRumah.trim(),
            noHp = warga.noHp.trim()
        )
        _wargaList.value = listOf(cleanWarga) + _wargaList.value
        recordImportantActivity(
            action = "Penambahan Data Warga",
            description = "Menambahkan data keluarga baru: ${cleanWarga.namaKepalaKeluarga} (${cleanWarga.blokRumah})",
            category = ActivityCategory.WARGA,
            priority = AlertPriority.LOW,
            targetTable = "families",
            targetId = cleanWarga.id,
            afterData = "${cleanWarga.namaKepalaKeluarga} • ${cleanWarga.blokRumah}"
        )

        repositoryScope.launch {
            var savedWarga = cleanWarga
            try {
                val dto = com.example.rtconnect.data.network.AuditWargaDto(
                    statusKeluarga = if (cleanWarga.isKepalaKeluarga) "KEPALA_KELUARGA" else "WARGA_BIASA",
                    namaLengkap = cleanWarga.namaKepalaKeluarga,
                    noKk = cleanWarga.noKk,
                    nik = cleanWarga.nikKepalaKeluarga,
                    blokRumah = cleanWarga.blokRumah,
                    noHp = cleanWarga.noHp,
                    jumlahAnggota = cleanWarga.jumlahAnggota,
                    kategoriWarga = cleanWarga.tipeWarga.name,
                    isUmkm = cleanWarga.isUmkm,
                    statusEkonomi = cleanWarga.statusEkonomi.name,
                    namaAnggotaKeluarga = cleanWarga.namaAnggotaKeluarga,
                    customTarifNominal = cleanWarga.customTarifNominal,
                    catatanTarif = cleanWarga.catatanTarif
                )
                val response = ApiClient.apiService.createAuditWarga(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: cleanWarga.id
                    savedWarga = cleanWarga.copy(id = realId)
                    _wargaList.value = _wargaList.value.map {
                        if (it.id == cleanWarga.id) savedWarga else it
                    }
                    Log.d(TAG, "Berhasil simpan audit_warga ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan audit_warga ke MySQL: ${e.message}")
            }

            // Buat tagihan awal di database agar tarif kategori warga langsung tercatat
            ensureCurrentBillForWargaInBackend(savedWarga)
        }
    }

    fun updateWarga(updated: Warga) {
        val cleanUpdated = updated.copy(
            namaKepalaKeluarga = updated.namaKepalaKeluarga.trim(),
            blokRumah = updated.blokRumah.trim(),
            noHp = updated.noHp.trim()
        )
        val previous = _wargaList.value.find { it.id == cleanUpdated.id } ?: return
        _wargaList.value = _wargaList.value.map { if (it.id == cleanUpdated.id) cleanUpdated else it }

        // Sinkronkan juga akun & sesi user yang terhubung ke warga ini
        val linkedAcc = _accounts.value.find { it.familyId == cleanUpdated.id }
        if (linkedAcc != null) {
            val updatedAcc = linkedAcc.copy(
                fullName = cleanUpdated.namaKepalaKeluarga,
                phoneNumber = cleanUpdated.noHp,
                blokRumah = cleanUpdated.blokRumah
            )
            mergeAccountLocally(updatedAcc)
            repositoryScope.launch { persistAccountToBackend(updatedAcc) }
        }
        val cur = _currentUser.value
        if (cur.role == UserRole.WARGA && cur.familyId == cleanUpdated.id) {
            _currentUser.value = cur.copy(
                fullName = cleanUpdated.namaKepalaKeluarga,
                phoneNumber = cleanUpdated.noHp,
                address = "${cleanUpdated.blokRumah}, RT 06 / RW 04"
            )
        }

        val isIdentityOrAddressChanged =
            previous.namaKepalaKeluarga != cleanUpdated.namaKepalaKeluarga ||
            previous.blokRumah != cleanUpdated.blokRumah
        recordImportantActivity(
            action = if (isIdentityOrAddressChanged) "Perubahan Kepala Keluarga / Alamat" else "Perubahan Informasi Warga",
            description = "Memperbarui data keluarga: ${cleanUpdated.namaKepalaKeluarga} (${cleanUpdated.blokRumah})",
            category = ActivityCategory.WARGA,
            priority = if (isIdentityOrAddressChanged) AlertPriority.MEDIUM else AlertPriority.LOW,
            targetTable = "families",
            targetId = cleanUpdated.id,
            beforeData = "${previous.namaKepalaKeluarga} • ${previous.blokRumah} (${previous.jumlahAnggota} jiwa)",
            afterData = "${cleanUpdated.namaKepalaKeluarga} • ${cleanUpdated.blokRumah} (${cleanUpdated.jumlahAnggota} jiwa)"
        )

        repositoryScope.launch {
            try {
                val updates = mapOf(
                    "status_keluarga" to if (cleanUpdated.isKepalaKeluarga) "KEPALA_KELUARGA" else "WARGA_BIASA",
                    "nama_lengkap" to cleanUpdated.namaKepalaKeluarga,
                    "no_kk" to cleanUpdated.noKk,
                    "nik" to cleanUpdated.nikKepalaKeluarga,
                    "blok_rumah" to cleanUpdated.blokRumah,
                    "no_hp" to cleanUpdated.noHp,
                    "jumlah_anggota" to cleanUpdated.jumlahAnggota,
                    "kategori_warga" to cleanUpdated.tipeWarga.name,
                    "is_umkm" to cleanUpdated.isUmkm,
                    "status_ekonomi" to cleanUpdated.statusEkonomi.name,
                    "nama_anggota_keluarga" to cleanUpdated.namaAnggotaKeluarga,
                    "custom_tarif_nominal" to cleanUpdated.customTarifNominal,
                    "catatan_tarif" to cleanUpdated.catatanTarif
                )
                ApiClient.apiService.updateAuditWarga("eq.${cleanUpdated.id}", updates)
                Log.d(TAG, "Berhasil update audit_warga di MySQL: ${cleanUpdated.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal update audit_warga di MySQL: ${e.message}")
            }
        }
    }

    fun deleteWarga(wargaId: String) {
        val target = _wargaList.value.find { it.id == wargaId } ?: return
        _wargaList.value = _wargaList.value.filterNot { it.id == wargaId }
        recordImportantActivity(
            action = "Penghapusan Data Warga",
            description = "Menghapus data keluarga: ${target.namaKepalaKeluarga} (${target.blokRumah})",
            category = ActivityCategory.WARGA,
            priority = AlertPriority.HIGH,
            targetTable = "families",
            targetId = target.id,
            beforeData = "${target.namaKepalaKeluarga} • KK ${target.noKk} • ${target.blokRumah}"
        )

        repositoryScope.launch {
            try {
                ApiClient.apiService.deleteAuditWarga("eq.$wargaId")
                Log.d(TAG, "Berhasil hapus audit_warga dari MySQL: $wargaId")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal hapus audit_warga dari MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 3. Kategori Iuran (CRUD via MySQL 'waste_categories')
    // =========================================================================
    private val _kategoriList = MutableStateFlow(
        listOf(
            KategoriIuran("kat-1", "Reguler", 25000, "Iuran bulanan sampah untuk rumah tangga umum"),
            KategoriIuran("kat-2", "Pengusaha", 50000, "Iuran bulanan untuk tempat usaha / UMKM warga"),
            KategoriIuran("kat-3", "Subsidi", 15000, "Iuran bulanan dengan subsidi (lansia / pra-sejahtera)")
        )
    )
    val kategoriList: StateFlow<List<KategoriIuran>> = _kategoriList.asStateFlow()

    private suspend fun fetchCategoriesFromBackend() {
        try {
            val remote = ApiClient.apiService.getWasteCategories()
            if (remote.isNotEmpty()) {
                _kategoriList.value = remote.map { dto ->
                    KategoriIuran(
                        id = dto.id ?: UUID.randomUUID().toString(),
                        nama = dto.name.trim(),
                        nominal = dto.amount.toLong(),
                        deskripsi = dto.description ?: "",
                        isActive = dto.isActive
                    )
                }.distinctBy { it.nama.lowercase().trim() }
                Log.d(TAG, "Berhasil memuat ${_kategoriList.value.size} kategori iuran unik dari database")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetchCategoriesFromBackend: ${e.message}")
        }
    }

    fun addKategori(kategori: KategoriIuran) {
        _kategoriList.value = _kategoriList.value + kategori
        addActivityLog("Tambah Kategori", "Membuat kategori iuran: ${kategori.nama}")

        repositoryScope.launch {
            try {
                val dto = WasteCategoryDto(
                    name = kategori.nama,
                    amount = kategori.nominal.toDouble(),
                    description = kategori.deskripsi,
                    isActive = kategori.isActive
                )
                val response = ApiClient.apiService.createWasteCategory(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: kategori.id
                    _kategoriList.value = _kategoriList.value.map {
                        if (it.id == kategori.id) it.copy(id = realId) else it
                    }
                    Log.d(TAG, "Berhasil simpan kategori ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan kategori ke MySQL: ${e.message}")
            }
        }
    }

    fun updateKategori(kategori: KategoriIuran) {
        val previous = _kategoriList.value.find { it.id == kategori.id } ?: return
        _kategoriList.value = _kategoriList.value.map { if (it.id == kategori.id) kategori else it }
        val isNominalChanged = previous.nominal != kategori.nominal
        recordImportantActivity(
            action = if (isNominalChanged) "Perubahan Nominal Iuran" else "Perubahan Kategori Iuran",
            description = "Memperbarui tarif iuran ${kategori.nama}: Rp${String.format("%,d", kategori.nominal).replace(',', '.')}",
            category = ActivityCategory.IURAN,
            priority = if (isNominalChanged) AlertPriority.MEDIUM else AlertPriority.LOW,
            targetTable = "waste_categories",
            targetId = kategori.id,
            beforeData = "${previous.nama}: Rp${String.format("%,d", previous.nominal).replace(',', '.')}",
            afterData = "${kategori.nama}: Rp${String.format("%,d", kategori.nominal).replace(',', '.')}"
        )

        repositoryScope.launch {
            try {
                val updates = mapOf(
                    "name" to kategori.nama,
                    "monthly_fee" to kategori.nominal.toLong(),
                    "description" to kategori.deskripsi,
                    "is_active" to kategori.isActive
                )
                ApiClient.apiService.updateWasteCategory("eq.${kategori.id}", updates)
                Log.d(TAG, "Berhasil update kategori di MySQL: ${kategori.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal update kategori di MySQL: ${e.message}")
            }
        }
    }

    fun deleteKategori(id: String) {
        _kategoriList.value = _kategoriList.value.filterNot { it.id == id }

        repositoryScope.launch {
            try {
                ApiClient.apiService.deleteWasteCategory("eq.$id")
                Log.d(TAG, "Berhasil hapus kategori dari MySQL: $id")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal hapus kategori dari MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 4. Pembayaran Sampah & Tagihan (CRUD via MySQL 'waste_bills')
    // =========================================================================
    private val _tagihanList = MutableStateFlow<List<TagihanIuran>>(emptyList())
    val tagihanList: StateFlow<List<TagihanIuran>> = _tagihanList.asStateFlow()

    fun getCurrentWarga(user: UserProfile, wargaList: List<Warga> = _wargaList.value): Warga? {
        return wargaList.find { w ->
            (!user.familyId.isNullOrBlank() && w.id == user.familyId) ||
                (user.phoneNumber.isNotBlank() && w.noHp.replace(" ", "") == user.phoneNumber.replace(" ", "")) ||
                (user.fullName.isNotBlank() && w.namaKepalaKeluarga.trim().equals(user.fullName.trim(), ignoreCase = true))
        }
    }

    private fun resolveCategoryForWarga(warga: Warga): KategoriIuran? {
        val targetName = when (warga.statusEkonomi) {
            StatusEkonomi.PENGUSAHA -> "Pengusaha"
            StatusEkonomi.SUBSIDI -> "Subsidi"
            StatusEkonomi.REGULER -> "Reguler"
        }
        return _kategoriList.value.find { it.nama.contains(targetName, ignoreCase = true) }
            ?: _kategoriList.value.firstOrNull()
    }

    private fun defaultNominalForWarga(warga: Warga): Long {
        warga.customTarifNominal?.let { return it }
        val custom = _customTarifMap[warga.id] ?: _customTarifMap[warga.namaKepalaKeluarga.trim().lowercase()]
        if (custom != null) return custom.first
        return resolveCategoryForWarga(warga)?.nominal ?: when (warga.statusEkonomi) {
            StatusEkonomi.PENGUSAHA -> 50000L
            StatusEkonomi.SUBSIDI -> 15000L
            StatusEkonomi.REGULER -> 25000L
        }
    }

    fun isWajibIuran(warga: Warga): Boolean {
        return warga.isKepalaKeluarga || warga.tipeWarga == TipeWarga.NON_PERMANEN
    }

    fun getTotalKepalaKeluarga(wargaList: List<Warga> = _wargaList.value): Int {
        return wargaList.count { it.isKepalaKeluarga }
    }

    fun getTotalJiwa(wargaList: List<Warga> = _wargaList.value): Int {
        return wargaList
            .filter { it.isKepalaKeluarga }
            .distinctBy { it.noKk.ifBlank { it.id } }
            .sumOf { it.jumlahAnggota } +
            wargaList.count { !it.isKepalaKeluarga && it.tipeWarga == TipeWarga.NON_PERMANEN }
    }

    fun getTagihanForPeriod(
        bulan: Int,
        tahun: Int,
        periodeNama: String,
        wargaList: List<Warga> = _wargaList.value,
        tagihanList: List<TagihanIuran> = _tagihanList.value
    ): List<TagihanIuran> {
        val validWargaIds = wargaList.map { it.id }.toSet()
        val existingForPeriod = tagihanList.filter {
            it.periodeBulan == bulan && it.periodeTahun == tahun && it.wargaId in validWargaIds
        }
        val existingWargaIds = existingForPeriod.map { it.wargaId }.toSet()

        val generatedForMissing = wargaList
            .filter { isWajibIuran(it) && it.id !in existingWargaIds }
            .map { warga ->
                val dueDay = _customDueDayMap[warga.id] ?: 15
                val isoDue = "$tahun-${bulan.toString().padStart(2, '0')}-${dueDay.toString().padStart(2, '0')}"
                TagihanIuran(
                    id = "bill-${warga.id}-$bulan-$tahun",
                    wargaId = warga.id,
                    namaWarga = warga.namaKepalaKeluarga,
                    blokRumah = warga.blokRumah,
                    kategoriNama = warga.kategoriIuranNama,
                    judul = "Iuran Sampah $periodeNama",
                    periodeBulan = bulan,
                    periodeTahun = tahun,
                    periodeNama = periodeNama,
                    nominal = defaultNominalForWarga(warga),
                    batasWaktu = isoDue,
                    status = StatusIuran.BELUM_DIBAYAR
                )
            }

        return existingForPeriod + generatedForMissing
    }

    fun getTagihanAktifForWarga(
        warga: Warga?,
        user: UserProfile,
        tagihanList: List<TagihanIuran> = _tagihanList.value
    ): TagihanIuran {
        val targetId = warga?.id ?: user.familyId
        val targetName = (warga?.namaKepalaKeluarga ?: user.fullName).trim()
        val myBills = tagihanList.filter { t ->
            (!targetId.isNullOrBlank() && t.wargaId == targetId) ||
                (targetName.isNotBlank() && t.namaWarga.trim().equals(targetName, ignoreCase = true))
        }

        val activeBill = myBills.find { it.status == StatusIuran.BELUM_DIBAYAR || it.status == StatusIuran.BELUM_LUNAS }
            ?: myBills.firstOrNull()

        if (activeBill != null) {
            return if (warga?.customTarifNominal != null && activeBill.status != StatusIuran.LUNAS) {
                activeBill.copy(nominal = warga.customTarifNominal)
            } else {
                activeBill
            }
        }

        // Jika warga belum punya record di waste_bills, bentuk tagihan sesuai kategori/tarifnya di database
        val effectiveWarga = warga ?: Warga(
            id = targetId ?: user.id,
            namaKepalaKeluarga = targetName.ifBlank { "Warga RT 06" },
            blokRumah = user.address.removeSuffix(", RT 06 / RW 04"),
            noHp = user.phoneNumber
        )
        val dueDay = _customDueDayMap[effectiveWarga.id] ?: 15
        val isoDue = "2026-11-${dueDay.toString().padStart(2, '0')}"
        return TagihanIuran(
            id = "bill-${effectiveWarga.id}-11-2026",
            wargaId = effectiveWarga.id,
            namaWarga = effectiveWarga.namaKepalaKeluarga,
            blokRumah = effectiveWarga.blokRumah,
            kategoriNama = effectiveWarga.kategoriIuranNama,
            judul = "Iuran Sampah November 2026",
            periodeBulan = 11,
            periodeTahun = 2026,
            periodeNama = "November 2026",
            nominal = defaultNominalForWarga(effectiveWarga),
            batasWaktu = isoDue,
            status = StatusIuran.BELUM_DIBAYAR
        )
    }

    fun getRiwayatForWarga(
        warga: Warga?,
        user: UserProfile,
        tagihanList: List<TagihanIuran> = _tagihanList.value
    ): List<TagihanIuran> {
        val targetId = warga?.id ?: user.familyId
        val targetName = (warga?.namaKepalaKeluarga ?: user.fullName).trim()
        return tagihanList.filter { t ->
            t.status == StatusIuran.LUNAS && (
                (!targetId.isNullOrBlank() && t.wargaId == targetId) ||
                    (targetName.isNotBlank() && t.namaWarga.trim().equals(targetName, ignoreCase = true))
                )
        }
    }

    private suspend fun ensureCurrentBillForWargaInBackend(warga: Warga) {
        if (!warga.id.matches(Regex("^[0-9a-fA-F-]{36}$"))) return
        val existing = _tagihanList.value.find {
            it.wargaId == warga.id && it.periodeBulan == 11 && it.periodeTahun == 2026
        }
        if (existing != null) return

        val cat = resolveCategoryForWarga(warga)
        val nominal = defaultNominalForWarga(warga)
        val dueDay = _customDueDayMap[warga.id] ?: 15
        val isoDue = "2026-11-${dueDay.toString().padStart(2, '0')}"
        try {
            val dto = WasteBillDto(
                familyId = warga.id,
                categoryId = cat?.id,
                title = "Iuran Sampah November 2026",
                periodMonth = 11,
                periodYear = 2026,
                periodName = "November 2026",
                amount = nominal.toDouble(),
                dueDate = isoDue,
                status = "BELUM_DIBAYAR"
            )
            val res = ApiClient.apiService.createWasteBill(dto)
            if (res.isNotEmpty()) {
                val created = res.first()
                val newTagihan = TagihanIuran(
                    id = created.id ?: UUID.randomUUID().toString(),
                    wargaId = warga.id,
                    namaWarga = warga.namaKepalaKeluarga,
                    blokRumah = warga.blokRumah,
                    kategoriNama = cat?.nama ?: warga.kategoriIuranNama,
                    judul = "Iuran Sampah November 2026",
                    periodeBulan = 11,
                    periodeTahun = 2026,
                    periodeNama = "November 2026",
                    nominal = created.amount.toLong(),
                    batasWaktu = created.dueDate,
                    status = StatusIuran.BELUM_DIBAYAR
                )
                _tagihanList.value = listOf(newTagihan) + _tagihanList.value
                Log.d(TAG, "Tagihan awal untuk ${warga.namaKepalaKeluarga} disimpan ke MySQL: ${newTagihan.id}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "ensureCurrentBillForWargaInBackend error (mungkin sudah ada): ${e.message}")
        }
    }

    private suspend fun fetchWasteBillsFromBackend() {
        try {
            val remote = ApiClient.apiService.getWasteBills()
            val paymentsByBillId = runCatching {
                ApiClient.apiService.getPayments().associateBy { it.billId }
            }.getOrDefault(emptyMap())
            val mapped = remote.map { dto ->
                val warga = _wargaList.value.find { it.id == dto.familyId }
                val kategori = _kategoriList.value.find { it.id == dto.categoryId }
                val custom = _customTarifMap[dto.familyId]
                    ?: _customTarifMap[warga?.namaKepalaKeluarga?.lowercase()?.trim()]
                val payment = dto.id?.let { paymentsByBillId[it] }

                val isPaid = dto.status == "LUNAS"
                val resolvedNominal = if (isPaid && dto.amount > 0) {
                    dto.amount.toLong()
                } else {
                    custom?.first ?: if (dto.amount > 0) dto.amount.toLong() else (warga?.let { defaultNominalForWarga(it) } ?: 0L)
                }

                TagihanIuran(
                    id = dto.id ?: UUID.randomUUID().toString(),
                    wargaId = dto.familyId ?: "",
                    namaWarga = warga?.namaKepalaKeluarga ?: "Warga RT 06",
                    blokRumah = warga?.blokRumah ?: "",
                    kategoriNama = kategori?.nama ?: warga?.kategoriIuranNama ?: "Reguler",
                    judul = "Iuran Sampah ${monthName(dto.periodMonth)} ${dto.periodYear}",
                    periodeBulan = dto.periodMonth,
                    periodeTahun = dto.periodYear,
                    periodeNama = "${monthName(dto.periodMonth)} ${dto.periodYear}",
                    nominal = resolvedNominal,
                    batasWaktu = dto.dueDate,
                    status = when (dto.status) {
                        "LUNAS" -> StatusIuran.LUNAS
                        "MENUNGGU_KONFIRMASI" -> StatusIuran.MENUNGGU_KONFIRMASI
                        "MENUNGGU_PEMBAYARAN" -> StatusIuran.MENUNGGU_PEMBAYARAN
                        "GAGAL" -> StatusIuran.GAGAL
                        else -> StatusIuran.BELUM_DIBAYAR
                    },
                    tanggalBayar = (dto.paidAt ?: payment?.paymentDate)?.take(10),
                    metodeBayar = dto.paymentMethod ?: payment?.paymentMethod,
                    namaPetugasPencatat = dto.recordedBy ?: payment?.recordedBy,
                    buktiFotoUri = payment?.receiptImageUrl
                )
            }
            _tagihanList.value = mapped

            // Sinkronkan statusIuran pada _wargaList sesuai tagihan terbarunya
            if (_wargaList.value.isNotEmpty()) {
                _wargaList.value = _wargaList.value.map { w ->
                    val wBill = mapped.find { it.wargaId == w.id }
                    if (wBill != null) w.copy(statusIuran = wBill.status) else w
                }
            }
            Log.d(TAG, "Berhasil memuat ${mapped.size} tagihan dari MySQL")
        } catch (e: Exception) {
            Log.e(TAG, "Error fetchWasteBillsFromBackend: ${e.message}")
        }
    }

    private fun monthName(month: Int): String = when (month) {
        1 -> "Januari"; 2 -> "Februari"; 3 -> "Maret"; 4 -> "April"
        5 -> "Mei"; 6 -> "Juni"; 7 -> "Juli"; 8 -> "Agustus"
        9 -> "September"; 10 -> "Oktober"; 11 -> "November"; else -> "Desember"
    }

    fun addTagihan(tagihan: TagihanIuran) {
        _tagihanList.value = listOf(tagihan) + _tagihanList.value
        addActivityLog("Buat Tagihan", "Menerbitkan tagihan iuran untuk ${tagihan.namaWarga} - ${tagihan.periodeNama}")

        repositoryScope.launch {
            try {
                val dto = WasteBillDto(
                    familyId = tagihan.wargaId,
                    title = tagihan.judul,
                    periodMonth = tagihan.periodeBulan,
                    periodYear = tagihan.periodeTahun,
                    periodName = tagihan.periodeNama,
                    amount = tagihan.nominal.toDouble(),
                    dueDate = tagihan.batasWaktu,
                    status = tagihan.status.name
                )
                val response = ApiClient.apiService.createWasteBill(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: tagihan.id
                    _tagihanList.value = _tagihanList.value.map {
                        if (it.id == tagihan.id) it.copy(id = realId) else it
                    }
                    Log.d(TAG, "Berhasil simpan tagihan ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan tagihan ke MySQL: ${e.message}")
            }
        }
    }

    fun catatPembayaranTunai(
        tagihanId: String,
        petugas: String,
        fallbackTagihan: TagihanIuran? = null,
        buktiFotoBase64: String? = null
    ) {
        val target = _tagihanList.value.find { it.id == tagihanId } ?: fallbackTagihan ?: return
        val prevStatus = target.status.name
        val todayIso = LocalDate.now().toString()
        val updatedTagihan = target.copy(
            status = StatusIuran.LUNAS,
            tanggalBayar = todayIso,
            metodeBayar = "Tunai ke Bendahara",
            namaPetugasPencatat = petugas,
            buktiFotoUri = buktiFotoBase64 ?: target.buktiFotoUri
        )

        if (_tagihanList.value.any { it.id == tagihanId }) {
            _tagihanList.value = _tagihanList.value.map { if (it.id == tagihanId) updatedTagihan else it }
        } else {
            _tagihanList.value = listOf(updatedTagihan) + _tagihanList.value
        }

        recordImportantActivity(
            action = "Perubahan Status Pembayaran Manual",
            description = "Mencatat pembayaran tunai ${target.namaWarga} (${target.periodeNama}) oleh $petugas",
            category = ActivityCategory.IURAN,
            priority = AlertPriority.MEDIUM,
            targetTable = "waste_bills",
            targetId = tagihanId,
            beforeData = "${target.namaWarga}: $prevStatus",
            afterData = "${target.namaWarga}: LUNAS (Tunai)"
        )

        repositoryScope.launch {
            try {
                var realBillId = tagihanId
                val isUuid = tagihanId.matches(Regex("^[0-9a-fA-F-]{36}$"))
                if (isUuid) {
                    ApiClient.apiService.updateWasteBill(
                        "eq.$tagihanId",
                        mapOf(
                            "status" to "LUNAS",
                            "paid_at" to todayIso,
                            "payment_method" to "Tunai ke Bendahara",
                            "recorded_by" to petugas
                        )
                    )
                } else {
                    val warga = _wargaList.value.find { it.id == target.wargaId }
                    val cat = warga?.let { resolveCategoryForWarga(it) }
                    val created = ApiClient.apiService.createWasteBill(
                        WasteBillDto(
                            familyId = target.wargaId,
                            categoryId = cat?.id,
                            title = target.judul,
                            periodMonth = target.periodeBulan,
                            periodYear = target.periodeTahun,
                            periodName = target.periodeNama,
                            amount = target.nominal.toDouble(),
                            dueDate = target.batasWaktu,
                            status = "LUNAS",
                            paidAt = todayIso,
                            paymentMethod = "Tunai ke Bendahara",
                            recordedBy = petugas
                        )
                    )
                    if (created.isNotEmpty()) {
                        realBillId = created.first().id ?: tagihanId
                        _tagihanList.value = _tagihanList.value.map {
                            if (it.id == tagihanId) it.copy(id = realBillId) else it
                        }
                    }
                }

                val paymentDto = PaymentDto(
                    billId = realBillId,
                    familyId = target.wargaId,
                    merchantOrderId = "TUNAI-${System.currentTimeMillis()}",
                    amount = target.nominal.toDouble(),
                    paymentMethod = "Tunai ke Bendahara",
                    status = "LUNAS",
                    paymentDate = todayIso,
                    receiptImageUrl = buktiFotoBase64,
                    recordedBy = petugas
                )
                ApiClient.apiService.createPayment(paymentDto)
                Log.d(TAG, "Berhasil simpan konfirmasi lunas & bukti ke MySQL: $realBillId")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan konfirmasi lunas di MySQL: ${e.message}")
            }
        }
    }

    fun updateStatusTagihan(
        tagihanId: String,
        newStatus: StatusIuran,
        fallbackTagihan: TagihanIuran? = null,
        metodePembayaran: String = "QRIS (Sandbox Simulator)"
    ) {
        val target = _tagihanList.value.find { it.id == tagihanId } ?: fallbackTagihan
        val todayIso = LocalDate.now().toString()
        val existingInList = _tagihanList.value.any { it.id == tagihanId }

        if (existingInList) {
            _tagihanList.value = _tagihanList.value.map {
                if (it.id == tagihanId) {
                    it.copy(
                        status = newStatus,
                        tanggalBayar = if (newStatus == StatusIuran.LUNAS) todayIso else it.tanggalBayar,
                        metodeBayar = if (newStatus == StatusIuran.LUNAS) metodePembayaran else it.metodeBayar
                    )
                } else it
            }
        } else if (target != null) {
            val updatedNew = target.copy(
                status = newStatus,
                tanggalBayar = if (newStatus == StatusIuran.LUNAS) todayIso else target.tanggalBayar,
                metodeBayar = if (newStatus == StatusIuran.LUNAS) metodePembayaran else target.metodeBayar
            )
            _tagihanList.value = listOf(updatedNew) + _tagihanList.value
        }

        repositoryScope.launch {
            try {
                val statusString = when (newStatus) {
                    StatusIuran.LUNAS -> "LUNAS"
                    StatusIuran.MENUNGGU_KONFIRMASI -> "MENUNGGU_KONFIRMASI"
                    StatusIuran.MENUNGGU_PEMBAYARAN -> "MENUNGGU_PEMBAYARAN"
                    StatusIuran.GAGAL -> "GAGAL"
                    else -> "BELUM_DIBAYAR"
                }

                val isUuid = tagihanId.matches(Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"))
                var realBillId = tagihanId

                if (!isUuid) {
                    // Cari keluarga yang benar sesuai target tagihan atau user yang sedang login
                    val family = _wargaList.value.find {
                        (target?.wargaId?.isNotBlank() == true && it.id == target.wargaId) ||
                            (!_currentUser.value.familyId.isNullOrBlank() && it.id == _currentUser.value.familyId) ||
                            (_currentUser.value.phoneNumber.isNotBlank() && it.noHp == _currentUser.value.phoneNumber)
                    } ?: _wargaList.value.firstOrNull()
                    val cat = family?.let { resolveCategoryForWarga(it) } ?: _kategoriList.value.firstOrNull()

                    if (family != null && cat != null) {
                        val rawDue = target?.batasWaktu ?: "2026-11-15"
                        val isoDue = if (rawDue.matches(Regex("^\\d{4}-\\d{2}-\\d{2}$"))) rawDue else "2026-11-15"
                        val billDto = WasteBillDto(
                            familyId = family.id,
                            categoryId = cat.id,
                            periodMonth = target?.periodeBulan ?: 11,
                            periodYear = target?.periodeTahun ?: 2026,
                            amount = target?.nominal?.toDouble() ?: defaultNominalForWarga(family).toDouble(),
                            dueDate = isoDue,
                            status = statusString
                        )
                        val insertedBill = ApiClient.apiService.createWasteBill(billDto)
                        if (insertedBill.isNotEmpty()) {
                            realBillId = insertedBill.first().id ?: UUID.randomUUID().toString()
                            _tagihanList.value = _tagihanList.value.map {
                                if (it.id == tagihanId) it.copy(id = realBillId, wargaId = family.id) else it
                            }
                            Log.d(TAG, "Berhasil insert tagihan baru ke MySQL: $realBillId")
                        }
                    }
                } else {
                    ApiClient.apiService.updateWasteBill(
                        "eq.$tagihanId",
                        mapOf("status" to statusString)
                    )
                    Log.d(TAG, "Berhasil update status tagihan di MySQL: $tagihanId -> $statusString")
                }

                // Jika status LUNAS, catat juga ke tabel payments di MySQL
                if (newStatus == StatusIuran.LUNAS && target != null) {
                    val family = _wargaList.value.find {
                        (target.wargaId.isNotBlank() && it.id == target.wargaId) ||
                            (!_currentUser.value.familyId.isNullOrBlank() && it.id == _currentUser.value.familyId) ||
                            (_currentUser.value.phoneNumber.isNotBlank() && it.noHp == _currentUser.value.phoneNumber)
                    } ?: _wargaList.value.firstOrNull()
                    val paymentDto = PaymentDto(
                        billId = if (realBillId.matches(Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"))) realBillId else null,
                        familyId = family?.id,
                        merchantOrderId = "QRIS-SANDBOX-${System.currentTimeMillis()}",
                        amount = target.nominal.toDouble(),
                        paymentMethod = metodePembayaran,
                        status = "LUNAS",
                        paymentDate = todayIso
                    )
                    ApiClient.apiService.createPayment(paymentDto)
                    Log.d(TAG, "Berhasil simpan payment ke MySQL: ${paymentDto.merchantOrderId}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan tagihan/pembayaran ke MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 5. Laporan & Pengaduan (CRUD via MySQL 'reports')
    // =========================================================================
    private val _laporanList = MutableStateFlow<List<Laporan>>(emptyList())
    val laporanList: StateFlow<List<Laporan>> = _laporanList.asStateFlow()

    private suspend fun fetchReportsFromBackend() {
        try {
            val remote = ApiClient.apiService.getReports()
            _laporanList.value = remote.map { dto ->
                Laporan(
                    id = dto.id ?: UUID.randomUUID().toString(),
                    judul = dto.title,
                    kategori = when (dto.category) {
                        "KEAMANAN" -> KategoriLaporan.KEAMANAN
                        "KEKERINGAN" -> KategoriLaporan.KEKERINGAN
                        "KEBERSIHAN" -> KategoriLaporan.LINGKUNGAN
                        "FASILITAS" -> KategoriLaporan.FASILITAS
                        else -> KategoriLaporan.SAMPAH
                    },
                    deskripsi = dto.description,
                    lokasi = dto.location,
                    tanggal = dto.createdAt?.take(10) ?: "Hari ini",
                    status = try {
                        StatusLaporan.valueOf(dto.status)
                    } catch (e: Exception) {
                        StatusLaporan.BARU
                    },
                    pelapor = "Warga RT 06",
                    fotoUrl = dto.photoUrl
                )
            }
            Log.d(TAG, "Berhasil memuat ${remote.size} laporan dari MySQL")
        } catch (e: Exception) {
            Log.e(TAG, "Error fetchReportsFromBackend: ${e.message}")
        }
    }

    fun addLaporan(laporan: Laporan) {
        _laporanList.value = listOf(laporan) + _laporanList.value
        recordImportantActivity(
            action = "Laporan Baru Masuk",
            description = "${laporan.pelapor}: ${laporan.judul} (${laporan.lokasi})",
            category = ActivityCategory.LAPORAN,
            priority = AlertPriority.LOW,
            targetTable = "reports",
            targetId = laporan.id,
            afterData = "${laporan.judul} • ${laporan.status.name}"
        )

        repositoryScope.launch {
            try {
                val catString = when (laporan.kategori) {
                    KategoriLaporan.KEAMANAN -> "KEAMANAN"
                    KategoriLaporan.KEKERINGAN -> "KEKERINGAN"
                    KategoriLaporan.LINGKUNGAN -> "KEBERSIHAN"
                    KategoriLaporan.SAMPAH -> "SAMPAH"
                    KategoriLaporan.LAINNYA -> laporan.kategoriKustom?.ifBlank { "LAINNYA" } ?: "LAINNYA"
                    else -> "LAINNYA"
                }
                val dto = ReportDto(
                    title = laporan.judul,
                    category = catString,
                    description = laporan.deskripsi,
                    location = laporan.lokasi,
                    photoUrl = laporan.fotoUrl,
                    status = laporan.status.name
                )
                val response = ApiClient.apiService.createReport(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: laporan.id
                    _laporanList.value = _laporanList.value.map {
                        if (it.id == laporan.id) it.copy(id = realId) else it
                    }
                    Log.d(TAG, "Berhasil simpan laporan ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan laporan ke MySQL: ${e.message}")
            }
        }
    }

    fun updateStatusLaporan(laporanId: String, status: StatusLaporan, tanggapan: String? = null) {
        val target = _laporanList.value.find { it.id == laporanId } ?: return
        val prevStatus = target.status
        val todayId = PeriodFilterHelper.formatDateId(java.time.LocalDate.now())
        _laporanList.value = _laporanList.value.map {
            if (it.id == laporanId) {
                it.copy(
                    status = status,
                    tanggapanRt = tanggapan ?: it.tanggapanRt,
                    tanggalTanggapan = todayId
                )
            } else it
        }
        val actionTitle = if (status == StatusLaporan.SELESAI) "Laporan Selesai Ditangani" else "Perubahan Status Laporan"
        recordImportantActivity(
            action = actionTitle,
            description = "Status laporan '${target.judul}' diubah dari ${prevStatus.name} menjadi ${status.name}",
            category = ActivityCategory.LAPORAN,
            priority = if (status == StatusLaporan.DITOLAK) AlertPriority.MEDIUM else AlertPriority.LOW,
            targetTable = "reports",
            targetId = laporanId,
            beforeData = "${target.judul}: ${prevStatus.name}",
            afterData = "${target.judul}: ${status.name}"
        )

        repositoryScope.launch {
            try {
                ApiClient.apiService.updateReportStatus("eq.$laporanId", mapOf("status" to status.name))
                Log.d(TAG, "Berhasil update status laporan di MySQL: $laporanId")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal update status laporan di MySQL: ${e.message}")
            }
        }
    }

    fun deleteLaporan(laporanId: String) {
        val target = _laporanList.value.find { it.id == laporanId } ?: return
        _laporanList.value = _laporanList.value.filterNot { it.id == laporanId }
        recordImportantActivity(
            action = "Penghapusan Laporan",
            description = "Menghapus laporan '${target.judul}' (${target.lokasi})",
            category = ActivityCategory.LAPORAN,
            priority = AlertPriority.HIGH,
            targetTable = "reports",
            targetId = laporanId,
            beforeData = "${target.judul} • Pelapor: ${target.pelapor} • Status: ${target.status.name}"
        )
        repositoryScope.launch {
            try {
                ApiClient.apiService.deleteReport("eq.$laporanId")
                Log.d(TAG, "Berhasil hapus laporan dari MySQL: $laporanId")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal hapus laporan dari MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 6. Pengumuman RT (CRUD via MySQL 'announcements')
    // =========================================================================
    private val _pengumumanList = MutableStateFlow<List<Pengumuman>>(emptyList())
    val pengumumanList: StateFlow<List<Pengumuman>> = _pengumumanList.asStateFlow()

    private suspend fun fetchAnnouncementsFromBackend() {
        try {
            val remote = ApiClient.apiService.getAnnouncements()
            val normalAnnouncements = mutableListOf<Pengumuman>()

            for (dto in remote) {
                when {
                    dto.title.startsWith(ACC_MARKER_PREFIX) -> {
                        runCatching {
                            val rec = gson.fromJson(dto.content, StoredAccountRecord::class.java)
                            if (rec != null && rec.email.isNotBlank()) {
                                val emailKey = rec.email.trim().lowercase()
                                dto.id?.let { remoteAccountAnnouncementIds[emailKey] = it }
                                val parsedRole = try { UserRole.valueOf(rec.role) } catch (_: Exception) { UserRole.WARGA }
                                mergeAccountLocally(
                                    UserAccount(
                                        id = rec.id,
                                        email = emailKey,
                                        phoneNumber = rec.phoneNumber,
                                        password = rec.password,
                                        fullName = rec.fullName,
                                        role = parsedRole,
                                        familyId = rec.familyId,
                                        blokRumah = rec.blokRumah
                                    )
                                )
                            }
                        }
                    }
                    dto.title.startsWith(TARIF_MARKER_PREFIX) -> {
                        runCatching {
                            val rec = gson.fromJson(dto.content, StoredCustomTarifRecord::class.java)
                            if (rec != null && rec.familyId.isNotBlank()) {
                                dto.id?.let { remoteTarifAnnouncementIds[rec.familyId] = it }
                                _customDueDayMap[rec.familyId] = rec.dueDay
                                if (rec.nominal != null) {
                                    _customTarifMap[rec.familyId] = Pair(rec.nominal, rec.catatan)
                                    if (rec.familyName.isNotBlank()) {
                                        _customTarifMap[rec.familyName.lowercase().trim()] = Pair(rec.nominal, rec.catatan)
                                    }
                                } else {
                                    _customTarifMap.remove(rec.familyId)
                                }
                            }
                        }
                    }
                    dto.title.startsWith(PERISTIWA_MARKER_PREFIX) -> {
                        runCatching {
                            val item = gson.fromJson(dto.content, PeristiwaRT::class.java)
                            if (item != null) {
                                val withId = if (dto.id != null) item.copy(id = dto.id) else item
                                if (_peristiwaList.value.none { it.id == withId.id }) {
                                    _peristiwaList.value = listOf(withId) + _peristiwaList.value
                                }
                            }
                        }
                    }
                    dto.title.startsWith(KUNJUNGAN_MARKER_PREFIX) -> {
                        runCatching {
                            val item = gson.fromJson(dto.content, KunjunganRT::class.java)
                            if (item != null) {
                                val withId = if (dto.id != null) item.copy(id = dto.id) else item
                                if (_kunjunganList.value.none { it.id == withId.id }) {
                                    _kunjunganList.value = listOf(withId) + _kunjunganList.value
                                }
                            }
                        }
                    }
                    dto.title.startsWith(WARGA_META_PREFIX) -> {
                        runCatching {
                            val meta = gson.fromJson(dto.content, StoredWargaMetaRecord::class.java)
                            if (meta != null && meta.familyId.isNotBlank()) {
                                _wargaMetaMap[meta.familyId] = meta
                                _wargaList.value = _wargaList.value.map { w ->
                                    if (w.id == meta.familyId) {
                                        w.copy(
                                            nikKepalaKeluarga = meta.nik.ifBlank { w.nikKepalaKeluarga },
                                            tipeWarga = runCatching { TipeWarga.valueOf(meta.tipeWarga) }.getOrDefault(TipeWarga.PERMANEN),
                                            isKepalaKeluarga = meta.isKepalaKeluarga,
                                            namaAnggotaKeluarga = meta.namaAnggotaKeluarga
                                        )
                                    } else w
                                }
                            }
                        }
                    }
                    else -> {
                        normalAnnouncements.add(
                            Pengumuman(
                                id = dto.id ?: UUID.randomUUID().toString(),
                                judul = dto.title,
                                isi = dto.content,
                                tanggal = dto.eventDate ?: "15 Nov 2026",
                                waktu = dto.eventTime ?: "08.00 WIB",
                                lokasi = dto.location ?: "Balai Warga RT 06",
                                penulis = "Ketua RT 06",
                                penting = dto.isImportant,
                                isPublished = dto.isPublished
                            )
                        )
                    }
                }
            }

            _pengumumanList.value = normalAnnouncements
            Log.d(TAG, "Berhasil memuat ${normalAnnouncements.size} pengumuman & ${remoteAccountAnnouncementIds.size} akun dari MySQL")
        } catch (e: Exception) {
            Log.e(TAG, "Error fetchAnnouncementsFromBackend: ${e.message}")
        }
    }

    fun addPengumuman(p: Pengumuman) {
        _pengumumanList.value = listOf(p) + _pengumumanList.value
        addActivityLog("Publikasi Pengumuman", "Membuat pengumuman baru: ${p.judul}")

        repositoryScope.launch {
            try {
                val dto = AnnouncementDto(
                    title = p.judul,
                    content = p.isi,
                    eventDate = p.tanggal,
                    eventTime = p.waktu,
                    location = p.lokasi,
                    isImportant = p.penting,
                    isPublished = p.isPublished
                )
                val response = ApiClient.apiService.createAnnouncement(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: p.id
                    _pengumumanList.value = _pengumumanList.value.map {
                        if (it.id == p.id) it.copy(id = realId) else it
                    }
                    Log.d(TAG, "Berhasil simpan pengumuman ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan pengumuman ke MySQL: ${e.message}")
            }
        }
    }

    fun updatePengumuman(p: Pengumuman) {
        _pengumumanList.value = _pengumumanList.value.map { if (it.id == p.id) p else it }
        addActivityLog("Update Pengumuman", "Memperbarui pengumuman: ${p.judul}")

        repositoryScope.launch {
            try {
                val updates = mapOf(
                    "title" to p.judul,
                    "content" to p.isi,
                    "event_date" to p.tanggal,
                    "event_time" to p.waktu,
                    "location" to p.lokasi,
                    "is_important" to p.penting,
                    "is_published" to p.isPublished
                )
                ApiClient.apiService.updateAnnouncement("eq.${p.id}", updates)
                Log.d(TAG, "Berhasil update pengumuman di MySQL: ${p.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal update pengumuman di MySQL: ${e.message}")
            }
        }
    }

    fun deletePengumuman(id: String) {
        _pengumumanList.value = _pengumumanList.value.filterNot { it.id == id }

        repositoryScope.launch {
            try {
                ApiClient.apiService.deleteAnnouncement("eq.$id")
                Log.d(TAG, "Berhasil hapus pengumuman dari MySQL: $id")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal hapus pengumuman dari MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 7. Bantuan Sosial (CRUD via MySQL 'social_assistance_*')
    // =========================================================================
    private val _programBansosList = MutableStateFlow<List<ProgramBansos>>(emptyList())
    val programBansosList: StateFlow<List<ProgramBansos>> = _programBansosList.asStateFlow()

    private val _penerimaBansosList = MutableStateFlow<List<PenerimaBansos>>(emptyList())
    val penerimaBansosList: StateFlow<List<PenerimaBansos>> = _penerimaBansosList.asStateFlow()

    private val _peristiwaList = MutableStateFlow<List<PeristiwaRT>>(emptyList())
    val peristiwaList: StateFlow<List<PeristiwaRT>> = _peristiwaList.asStateFlow()

    private val _kunjunganList = MutableStateFlow<List<KunjunganRT>>(emptyList())
    val kunjunganList: StateFlow<List<KunjunganRT>> = _kunjunganList.asStateFlow()

    private suspend fun fetchPeristiwaAndKunjunganFromBackend() {
        runCatching {
            val remoteP = ApiClient.apiService.getPeristiwaRt()
            if (remoteP.isNotEmpty()) {
                _peristiwaList.value = remoteP.map {
                    PeristiwaRT(
                        id = it.id ?: UUID.randomUUID().toString(),
                        judul = it.judul,
                        deskripsi = it.deskripsi,
                        tanggal = it.tanggal,
                        fotoUri = it.fotoUri
                    )
                }
            }
        }
        runCatching {
            val remoteK = ApiClient.apiService.getKunjunganRt()
            if (remoteK.isNotEmpty()) {
                _kunjunganList.value = remoteK.map {
                    KunjunganRT(
                        id = it.id ?: UUID.randomUUID().toString(),
                        namaTamu = it.namaTamu,
                        keperluan = it.keperluan,
                        tanggal = it.tanggal,
                        fotoUri = it.fotoUri
                    )
                }
            }
        }
    }

    fun addPeristiwa(peristiwa: PeristiwaRT) {
        _peristiwaList.value = listOf(peristiwa) + _peristiwaList.value
        repositoryScope.launch {
            val savedToTable = runCatching {
                val res = ApiClient.apiService.createPeristiwaRt(
                    com.example.rtconnect.data.network.PeristiwaRtDto(
                        id = peristiwa.id,
                        judul = peristiwa.judul,
                        deskripsi = peristiwa.deskripsi,
                        tanggal = peristiwa.tanggal,
                        fotoUri = peristiwa.fotoUri
                    )
                )
                res.isNotEmpty()
            }.getOrDefault(false)

            if (!savedToTable) {
                runCatching {
                    ApiClient.apiService.createAnnouncement(
                        AnnouncementDto(
                            title = "$PERISTIWA_MARKER_PREFIX${peristiwa.id}",
                            content = gson.toJson(peristiwa),
                            eventDate = peristiwa.tanggal,
                            isPublished = false
                        )
                    )
                }.onFailure { Log.e(TAG, "Error create peristiwa", it) }
            }
        }
    }

    fun deletePeristiwa(id: String) {
        _peristiwaList.value = _peristiwaList.value.filterNot { it.id == id }
        repositoryScope.launch {
            runCatching { ApiClient.apiService.deletePeristiwaRt("eq.$id") }
        }
    }

    fun addKunjungan(kunjungan: KunjunganRT) {
        _kunjunganList.value = listOf(kunjungan) + _kunjunganList.value
        repositoryScope.launch {
            val savedToTable = runCatching {
                val res = ApiClient.apiService.createKunjunganRt(
                    com.example.rtconnect.data.network.KunjunganRtDto(
                        id = kunjungan.id,
                        namaTamu = kunjungan.namaTamu,
                        keperluan = kunjungan.keperluan,
                        tanggal = kunjungan.tanggal,
                        fotoUri = kunjungan.fotoUri
                    )
                )
                res.isNotEmpty()
            }.getOrDefault(false)

            if (!savedToTable) {
                runCatching {
                    ApiClient.apiService.createAnnouncement(
                        AnnouncementDto(
                            title = "$KUNJUNGAN_MARKER_PREFIX${kunjungan.id}",
                            content = gson.toJson(kunjungan),
                            eventDate = kunjungan.tanggal,
                            isPublished = false
                        )
                    )
                }.onFailure { Log.e(TAG, "Error create kunjungan", it) }
            }
        }
    }

    fun deleteKunjungan(id: String) {
        _kunjunganList.value = _kunjunganList.value.filterNot { it.id == id }
        repositoryScope.launch {
            runCatching { ApiClient.apiService.deleteKunjunganRt("eq.$id") }
        }
    }

    fun saveWargaMeta(warga: Warga) {
        val meta = StoredWargaMetaRecord(
            familyId = warga.id,
            nik = warga.nikKepalaKeluarga,
            tipeWarga = warga.tipeWarga.name,
            isKepalaKeluarga = warga.isKepalaKeluarga,
            namaAnggotaKeluarga = warga.namaAnggotaKeluarga
        )
        _wargaMetaMap[warga.id] = meta
        repositoryScope.launch {
            runCatching {
                ApiClient.apiService.createAnnouncement(
                    AnnouncementDto(
                        title = "$WARGA_META_PREFIX${warga.id}",
                        content = gson.toJson(meta),
                        isPublished = false
                    )
                )
            }.onFailure { Log.e(TAG, "Error save warga meta", it) }
        }
    }

    private suspend fun fetchBansosFromBackend() {
        try {
            val progRemote = ApiClient.apiService.getSocialAssistancePrograms()
            _programBansosList.value = progRemote.map { dto ->
                ProgramBansos(
                    id = dto.id ?: UUID.randomUUID().toString(),
                    namaProgram = dto.name,
                    periode = dto.period,
                    kriteria = dto.criteria,
                    kuota = dto.quota,
                    status = if (dto.isActive) "Aktif" else "Selesai",
                    isActive = dto.isActive
                )
            }
            Log.d(TAG, "Berhasil memuat ${progRemote.size} program bansos dari MySQL")

            val recipRemote = ApiClient.apiService.getSocialAssistanceRecipients()
            _penerimaBansosList.value = recipRemote.map { dto ->
                val warga = _wargaList.value.find { it.id == dto.familyId }
                val prog = _programBansosList.value.find { it.id == dto.programId }
                PenerimaBansos(
                    id = dto.id ?: UUID.randomUUID().toString(),
                    programId = dto.programId,
                    programNama = prog?.namaProgram ?: "Bansos RT 06",
                    namaPenerima = dto.recipientName ?: warga?.namaKepalaKeluarga ?: "Warga RT",
                    noKk = dto.nik ?: warga?.noKk ?: "-",
                    blokRumah = dto.blockNumber ?: warga?.blokRumah ?: "-",
                    statusPenyaluran = dto.disbursementStatus,
                    tanggalPenyaluran = dto.disbursedAt?.take(10),
                    catatan = dto.notes ?: ""
                )
            }
            Log.d(TAG, "Berhasil memuat ${recipRemote.size} penerima bansos dari MySQL")
        } catch (e: Exception) {
            Log.e(TAG, "Error fetchBansosFromBackend: ${e.message}")
        }
    }

    fun addProgramBansos(program: ProgramBansos) {
        _programBansosList.value = listOf(program) + _programBansosList.value
        addActivityLog("Buat Program Bansos", "Membuat program: ${program.namaProgram}")

        repositoryScope.launch {
            try {
                val dto = SocialAssistanceProgramDto(
                    name = program.namaProgram,
                    period = program.periode,
                    criteria = program.kriteria,
                    quota = program.kuota,
                    isActive = program.status == "Aktif" || program.isActive
                )
                val response = ApiClient.apiService.createSocialAssistanceProgram(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: program.id
                    _programBansosList.value = _programBansosList.value.map {
                        if (it.id == program.id) it.copy(id = realId) else it
                    }
                    Log.d(TAG, "Berhasil simpan program bansos ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan program bansos ke MySQL: ${e.message}")
            }
        }
    }

    fun updateProgramBansos(program: ProgramBansos) {
        _programBansosList.value = _programBansosList.value.map {
            if (it.id == program.id) program else it
        }
        addActivityLog("Update Program Bansos", "Memperbarui program: ${program.namaProgram}")

        repositoryScope.launch {
            try {
                val updates = mapOf(
                    "name" to program.namaProgram,
                    "period" to program.periode,
                    "criteria" to program.kriteria,
                    "quota" to program.kuota,
                    "is_active" to (program.status == "Aktif" || program.isActive)
                )
                ApiClient.apiService.updateSocialAssistanceProgram("eq.${program.id}", updates)
                Log.d(TAG, "Berhasil update program bansos di MySQL: ${program.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal update program bansos di MySQL: ${e.message}")
            }
        }
    }

    fun deleteProgramBansos(id: String) {
        val target = _programBansosList.value.find { it.id == id }
        _programBansosList.value = _programBansosList.value.filterNot { it.id == id }
        _penerimaBansosList.value = _penerimaBansosList.value.filterNot { it.programId == id }
        if (target != null) {
            addActivityLog("Hapus Program Bansos", "Menghapus program: ${target.namaProgram}")
        }

        repositoryScope.launch {
            try {
                ApiClient.apiService.deleteSocialAssistanceProgram("eq.$id")
                Log.d(TAG, "Berhasil hapus program bansos dari MySQL: $id")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal hapus program bansos dari MySQL: ${e.message}")
            }
        }
    }

    fun addPenerimaBansos(penerima: PenerimaBansos) {
        _penerimaBansosList.value = listOf(penerima) + _penerimaBansosList.value
        addActivityLog("Tambah Penerima Bansos", "Mendaftarkan ${penerima.namaPenerima} ke program ${penerima.programNama}")

        repositoryScope.launch {
            try {
                // Cari family ID jika ada di _wargaList
                val family = _wargaList.value.find { it.noKk == penerima.noKk || it.namaKepalaKeluarga == penerima.namaPenerima }
                val familyId = family?.id ?: UUID.randomUUID().toString()
                val dto = SocialAssistanceRecipientDto(
                    programId = penerima.programId,
                    familyId = familyId,
                    disbursementStatus = penerima.statusPenyaluran,
                    notes = penerima.catatan
                )
                val response = ApiClient.apiService.createSocialAssistanceRecipient(dto)
                if (response.isNotEmpty()) {
                    val realId = response.first().id ?: penerima.id
                    _penerimaBansosList.value = _penerimaBansosList.value.map {
                        if (it.id == penerima.id) it.copy(id = realId) else it
                    }
                    Log.d(TAG, "Berhasil simpan penerima bansos ke MySQL: $realId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan penerima bansos ke MySQL: ${e.message}")
            }
        }
    }

    fun updateStatusPenyaluran(penerimaId: String, newStatus: String) {
        _penerimaBansosList.value = _penerimaBansosList.value.map {
            if (it.id == penerimaId) it.copy(statusPenyaluran = newStatus, tanggalPenyaluran = "11 Nov 2026") else it
        }
        addActivityLog("Update Status Bansos", "Mengubah status penyaluran menjadi $newStatus")

        repositoryScope.launch {
            try {
                ApiClient.apiService.updateSocialAssistanceRecipient(
                    "eq.$penerimaId",
                    mapOf(
                        "disbursement_status" to newStatus,
                        "disbursed_at" to "2026-11-11T10:00:00Z"
                    )
                )
                Log.d(TAG, "Berhasil update status bansos di MySQL: $penerimaId -> $newStatus")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal update status bansos di MySQL: ${e.message}")
            }
        }
    }

    fun deletePenerimaBansos(id: String) {
        val target = _penerimaBansosList.value.find { it.id == id }
        _penerimaBansosList.value = _penerimaBansosList.value.filterNot { it.id == id }
        if (target != null) {
            addActivityLog("Hapus Penerima Bansos", "Menghapus ${target.namaPenerima} dari daftar penerima")
        }

        repositoryScope.launch {
            try {
                ApiClient.apiService.deleteSocialAssistanceRecipient("eq.$id")
                Log.d(TAG, "Berhasil hapus penerima bansos dari MySQL: $id")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal hapus penerima bansos dari MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 7.1 Atur Tarif Khusus per Warga Tertentu (Kategori Khusus RT)
    // =========================================================================
    fun setCustomTarifWarga(wargaId: String, customNominal: Long?, catatan: String?, tanggalJatuhTempo: Int = 15) {
        val targetWarga = _wargaList.value.find { it.id == wargaId }
        val targetNama = targetWarga?.namaKepalaKeluarga
        val effectiveNominal = customNominal ?: targetWarga?.let {
            resolveCategoryForWarga(it)?.nominal ?: 25000L
        } ?: 25000L
        val safeDueDay = tanggalJatuhTempo.coerceIn(1, 28)
        val isoDueDate = "2026-11-${safeDueDay.toString().padStart(2, '0')}"

        _customDueDayMap[wargaId] = safeDueDay
        if (customNominal != null) {
            _customTarifMap[wargaId] = Pair(customNominal, catatan)
            if (!targetNama.isNullOrBlank()) {
                _customTarifMap[targetNama.lowercase().trim()] = Pair(customNominal, catatan)
            }
        } else {
            _customTarifMap.remove(wargaId)
            if (!targetNama.isNullOrBlank()) {
                _customTarifMap.remove(targetNama.lowercase().trim())
            }
        }

        _wargaList.value = _wargaList.value.map {
            if (it.id == wargaId || (targetNama != null && it.namaKepalaKeluarga.equals(targetNama, ignoreCase = true))) {
                it.copy(
                    customTarifNominal = customNominal,
                    catatanTarif = catatan
                )
            } else it
        }

        // Hanya perbarui tagihan yang BELUM LUNAS; tagihan yang sudah LUNAS tetap terkunci nominal aslinya
        _tagihanList.value = _tagihanList.value.map {
            val isSameWarga = it.wargaId == wargaId || (targetNama != null && it.namaWarga.equals(targetNama, ignoreCase = true))
            if (isSameWarga && it.status != StatusIuran.LUNAS) {
                it.copy(
                    nominal = effectiveNominal,
                    batasWaktu = "${it.periodeTahun}-${it.periodeBulan.toString().padStart(2, '0')}-${safeDueDay.toString().padStart(2, '0')}"
                )
            } else it
        }

        addActivityLog("Atur Tarif Khusus", "Menetapkan tarif Rp${String.format("%,d", effectiveNominal)} (Jatuh tempo tgl $safeDueDay) untuk warga ${targetNama ?: wargaId}")

        repositoryScope.launch {
            try {
                // 0. Simpan langsung ke tabel audit_warga di MySQL
                runCatching {
                    ApiClient.apiService.updateAuditWarga(
                        "eq.$wargaId",
                        mapOf(
                            "custom_tarif_nominal" to customNominal,
                            "catatan_tarif" to catatan
                        )
                    )
                }

                // 1. Simpan metadata tarif khusus & tanggal jatuh tempo ke MySQL
                val tarifPayload = gson.toJson(
                    StoredCustomTarifRecord(
                        familyId = wargaId,
                        familyName = targetNama ?: "",
                        nominal = customNominal,
                        catatan = catatan,
                        dueDay = safeDueDay
                    )
                )
                val existingTarifRow = remoteTarifAnnouncementIds[wargaId]
                if (!existingTarifRow.isNullOrBlank()) {
                    ApiClient.apiService.updateAnnouncement("eq.$existingTarifRow", mapOf("content" to tarifPayload))
                } else {
                    val res = ApiClient.apiService.createAnnouncement(
                        AnnouncementDto(
                            title = "$TARIF_MARKER_PREFIX$wargaId",
                            content = tarifPayload,
                            isImportant = false,
                            isPublished = false
                        )
                    )
                    res.firstOrNull()?.id?.let { remoteTarifAnnouncementIds[wargaId] = it }
                }

                // 2. Hanya update tagihan di waste_bills MySQL yang statusnya BELUM LUNAS
                val unpaidUuidBills = _tagihanList.value.filter {
                    val isSameWarga = it.wargaId == wargaId || (targetNama != null && it.namaWarga.equals(targetNama, ignoreCase = true))
                    isSameWarga && it.status != StatusIuran.LUNAS && it.id.matches(Regex("^[0-9a-fA-F-]{36}$"))
                }
                for (b in unpaidUuidBills) {
                    val billDue = "${b.periodeTahun}-${b.periodeBulan.toString().padStart(2, '0')}-${safeDueDay.toString().padStart(2, '0')}"
                    ApiClient.apiService.updateWasteBill(
                        "eq.${b.id}",
                        mapOf(
                            "amount" to effectiveNominal.toDouble(),
                            "due_date" to billDue
                        )
                    )
                }
                Log.d(TAG, "Berhasil simpan tarif khusus ke audit_warga MySQL (tagihan LUNAS tetap aman): $wargaId -> Rp$effectiveNominal")
            } catch (e: Exception) {
                Log.e(TAG, "Gagal simpan tarif khusus ke MySQL: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 8. Notifikasi (Activity Alert Center)
    // =========================================================================
    private val _notifications = MutableStateFlow<List<AppNotification>>(emptyList())
    val notifications: StateFlow<List<AppNotification>> = _notifications.asStateFlow()

    fun markNotificationAsRead(id: String) {
        _notifications.value = _notifications.value.map { if (it.id == id) it.copy(isRead = true) else it }
        repositoryScope.launch {
            runCatching {
                ApiClient.apiService.updateNotification("eq.$id", mapOf("is_read" to true))
            }
        }
    }

    fun markAllAdminNotificationsAsRead() {
        if (_currentUser.value.role != UserRole.ADMIN) return
        val unreadIds = _notifications.value.filter { it.forAdmin && !it.isRead }.map { it.id }
        _notifications.value = _notifications.value.map {
            if (it.forAdmin) it.copy(isRead = true) else it
        }
        repositoryScope.launch {
            unreadIds.forEach { id ->
                runCatching {
                    ApiClient.apiService.updateNotification("eq.$id", mapOf("is_read" to true))
                }
            }
        }
    }

    fun getUnreadAdminNotificationCount(): Int {
        if (_currentUser.value.role != UserRole.ADMIN) return 0
        return _notifications.value.count { it.forAdmin && !it.isRead }
    }

    fun getNotificationsForCurrentUser(): List<AppNotification> {
        return if (_currentUser.value.role == UserRole.ADMIN) {
            _notifications.value.filter { it.forAdmin }
        } else {
            _notifications.value.filter { !it.forAdmin }
        }
    }

    fun getActivityLogsForCurrentUser(): List<ActivityLog> {
        return if (_currentUser.value.role == UserRole.ADMIN) {
            _activityLogs.value
        } else {
            emptyList()
        }
    }

    private fun addNotification(n: AppNotification) {
        _notifications.value = listOf(n) + _notifications.value
    }

    // =========================================================================
    // 9. Activity Logs (Permanent Audit Trail)
    // =========================================================================
    private val _activityLogs = MutableStateFlow<List<ActivityLog>>(emptyList())
    val activityLogs: StateFlow<List<ActivityLog>> = _activityLogs.asStateFlow()

    private suspend fun fetchActivityLogsFromBackend() {
        runCatching {
            val remote = ApiClient.apiService.getActivityLogs()
            if (remote.isNotEmpty()) {
                _activityLogs.value = remote.map { dto ->
                    val rawCreated = dto.createdAt ?: ""
                    val datePart = rawCreated.take(10)
                    val timePart = if (rawCreated.length >= 16) rawCreated.substring(11, 16) else ""
                    ActivityLog(
                        id = dto.id ?: UUID.randomUUID().toString(),
                        action = dto.action,
                        description = dto.description ?: dto.action,
                        timeAgo = if (timePart.isNotBlank()) "$datePart • $timePart" else datePart,
                        actorId = dto.adminId ?: "",
                        actorName = dto.actorName ?: "Pengurus RT 06",
                        category = runCatching { ActivityCategory.valueOf(dto.category ?: "ADMINISTRASI") }.getOrDefault(ActivityCategory.ADMINISTRASI),
                        targetId = dto.targetId ?: "",
                        beforeData = dto.beforeData,
                        afterData = dto.afterData,
                        priority = runCatching { AlertPriority.valueOf(dto.priority ?: "LOW") }.getOrDefault(AlertPriority.LOW),
                        createdAt = rawCreated,
                        dateIso = datePart
                    )
                }
            }
        }
    }

    fun recordImportantActivity(
        action: String,
        description: String,
        category: ActivityCategory,
        priority: AlertPriority,
        targetTable: String = "",
        targetId: String = "",
        beforeData: String? = null,
        afterData: String? = null
    ) {
        val nowDate = java.time.LocalDate.now()
        val nowTime = java.time.LocalTime.now()
        val timeStr = String.format("%02d:%02d", nowTime.hour, nowTime.minute)
        val dateIso = nowDate.toString()
        val formattedCreated = "${com.example.rtconnect.util.PeriodFilterHelper.formatDateId(nowDate)} • $timeStr"
        val actor = _currentUser.value
        val logId = UUID.randomUUID().toString()

        val log = ActivityLog(
            id = logId,
            action = action,
            description = description,
            timeAgo = "Baru saja • $timeStr",
            actorId = actor.id,
            actorName = actor.fullName,
            category = category,
            targetId = targetId,
            beforeData = beforeData,
            afterData = afterData,
            priority = priority,
            createdAt = formattedCreated,
            dateIso = dateIso
        )
        _activityLogs.value = listOf(log) + _activityLogs.value

        val notifType = when (category) {
            ActivityCategory.WARGA -> NotificationType.WARGA
            ActivityCategory.IURAN -> NotificationType.PEMBAYARAN
            ActivityCategory.LAPORAN -> NotificationType.LAPORAN
            ActivityCategory.ADMINISTRASI -> NotificationType.ADMINISTRASI
        }
        val alert = AppNotification(
            id = UUID.randomUUID().toString(),
            title = action,
            message = description,
            timestamp = "Baru saja • $timeStr",
            type = notifType,
            isRead = false,
            forAdmin = true,
            category = category,
            priority = priority,
            actorName = actor.fullName,
            dateIso = dateIso,
            activityLogId = logId
        )
        _notifications.value = listOf(alert) + _notifications.value

        repositoryScope.launch {
            runCatching {
                ApiClient.apiService.createActivityLog(
                    ActivityLogDto(
                        action = action,
                        targetTable = targetTable.ifBlank { category.name.lowercase() },
                        targetId = targetId.ifBlank { null },
                        actorName = actor.fullName,
                        category = category.name,
                        priority = priority.name,
                        description = description,
                        beforeData = beforeData,
                        afterData = afterData
                    )
                )
            }
            runCatching {
                ApiClient.apiService.createNotification(
                    NotificationDto(
                        title = action,
                        body = description,
                        type = notifType.name,
                        referenceId = logId,
                        isRead = false,
                        priority = priority.name,
                        category = category.name,
                        actorName = actor.fullName,
                        forAdmin = true
                    )
                )
            }
        }
    }

    private fun addActivityLog(action: String, description: String) {
        recordImportantActivity(
            action = action,
            description = description,
            category = ActivityCategory.ADMINISTRASI,
            priority = AlertPriority.LOW
        )
    }
}
