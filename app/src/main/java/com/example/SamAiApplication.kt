package com.example

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.data.cache.SmartTranslationCache
import com.example.data.local.AppDatabase
import com.example.data.local.DictionaryData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SamAiApplication : Application(), ImageLoaderFactory {

    private val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            try {
                db.execSQL("ALTER TABLE translations ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0")
            } catch (e: Exception) {
                Log.w("SamAiApplication", "Migration 13->14 notice: ${e.message}")
            }
        }
    }

    val database: AppDatabase by lazy {
        try {
            Room.databaseBuilder(
                applicationContext,
                AppDatabase::class.java,
                "sam_ai_db"
            )
                .addMigrations(MIGRATION_13_14)
                .fallbackToDestructiveMigration()
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
        } catch (e: Throwable) {
            Log.e("SamAiApplication", "Error building persistent DB, using in-memory fallback", e)
            try {
                Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            } catch (fatal: Throwable) {
                Log.e("SamAiApplication", "Fatal DB error, emergency init", fatal)
                Room.inMemoryDatabaseBuilder(this, AppDatabase::class.java).build()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        try {
            com.example.util.TechnicalErrorTracker.init(this)
        } catch (_: Throwable) {}

        // 1. Initialiser le cache d'actualités local dès l'ouverture (App Check & Firebase sont initialisés dans MainActivity.onCreate avant tout appel Firebase)
        try {
            com.example.data.repository.NewsRepository.initContext(this)
        } catch (t: Throwable) {
            Log.w("SamAiApplication", "News cache init fallback: ${t.message}")
            com.example.util.TechnicalErrorTracker.record("Démarrage Actualités", t)
        }

        // Précharger immédiatement en mémoire les 2 premières images de l'accueil (sans supprimer le cache disque)
        try {
            val loader = newImageLoader()
            val firstMoore = com.example.data.local.BurkinaVisualData.visualCatalog.firstOrNull()
            val firstDioula = com.example.data.local.BurkinaDioulaVisualData.visualCatalog.firstOrNull()
            listOfNotNull(
                firstMoore?.localDrawable ?: firstMoore?.imageUrl?.ifEmpty { null },
                firstDioula?.localDrawable ?: firstDioula?.imageUrl?.ifEmpty { null }
            ).forEach { source ->
                loader.enqueue(
                    coil.request.ImageRequest.Builder(this)
                        .data(source)
                        .size(720, 420)
                        .allowHardware(true)
                        .crossfade(false)
                        .build()
                )
            }
        } catch (_: Throwable) {}

        // 2. Seeding et mise à jour de la base de données en arrière-plan
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = getSharedPreferences("sam_traduction_prefs", MODE_PRIVATE)
                val seedVersion = prefs.getInt("db_seed_version", 0)
                val currentTargetVersion = 8

                if (seedVersion < currentTargetVersion) {
                    val dao = database.linguisticDao()
                    val desiredByKey = LinkedHashMap<String, com.example.data.local.LinguisticKnowledge>()

                    fun registerDesired(entry: com.example.data.local.LinguisticKnowledge) {
                        val key = com.example.data.engine.DictionaryLookupEngine.normalizeEntryDedupeKey(
                            entry.word,
                            entry.translation,
                            entry.language
                        )
                        if (key !in desiredByKey) {
                            val resolvedPronunciation = com.example.data.engine.DictionaryLookupEngine.resolveDisplayPronunciation(
                                entry.pronunciation,
                                entry.word,
                                entry.language
                            )
                            desiredByKey[key] = entry.copy(pronunciation = resolvedPronunciation)
                        }
                    }

                    // 1. Official Dioula Corpus & Numbers
                    com.example.data.local.DioulaKnowledgeData.seedDioulaDatabase().forEach(::registerDesired)

                    // 2. Official Authoritative Reference updates for Mooré
                    DictionaryData.AUTHORITATIVE_REFERENCE_ENTRIES.forEach { ref ->
                        registerDesired(
                            com.example.data.local.LinguisticKnowledge(
                                word = ref.moore,
                                translation = ref.french,
                                language = "Mooré",
                                variants = ref.variants,
                                synonyms = ref.synonyms,
                                category = ref.category,
                                status = "validated",
                                confidenceLevel = 100,
                                difficulty = ref.difficulty,
                                level = 1,
                                pronunciation = ref.pronunciation,
                                source = "Mise à jour officielle Mooré de Sam Traduction"
                            )
                        )
                    }

                    // 3. Full dictionary Mooré entries (incluant DictionarySupplementData sans doublons)
                    DictionaryData.seedDatabase().forEach(::registerDesired)

                    // 4. Déduplication de la base SQLite existante + insertion uniquement des manquants
                    val existingRows = dao.getAllKnowledgeOnce()
                    val seenDbKeys = HashMap<String, com.example.data.local.LinguisticKnowledge>(existingRows.size)
                    val duplicateIds = mutableListOf<Long>()

                    for (row in existingRows) {
                        val key = com.example.data.engine.DictionaryLookupEngine.normalizeEntryDedupeKey(
                            row.word,
                            row.translation,
                            row.language
                        )
                        if (key in seenDbKeys) {
                            duplicateIds.add(row.id)
                        } else {
                            seenDbKeys[key] = row
                            val desired = desiredByKey[key]
                            val resolvedPronunciation = com.example.data.engine.DictionaryLookupEngine.resolveDisplayPronunciation(
                                desired?.pronunciation ?: row.pronunciation,
                                row.word,
                                row.language
                            )
                            val mergedVariants = desired?.variants?.takeIf { it.isNotBlank() } ?: row.variants
                            if (resolvedPronunciation != row.pronunciation || mergedVariants != row.variants) {
                                dao.updatePronunciationAndVariants(row.id, resolvedPronunciation, mergedVariants)
                            }
                        }
                    }

                    if (duplicateIds.isNotEmpty()) {
                        duplicateIds.chunked(400).forEach { chunk ->
                            dao.deleteByIds(chunk)
                        }
                    }

                    val toInsert = desiredByKey.entries
                        .filter { (key, _) -> key !in seenDbKeys }
                        .map { it.value }

                    if (toInsert.isNotEmpty()) {
                        toInsert.chunked(500).forEach { chunk ->
                            dao.insertAll(chunk)
                        }
                    }
                    prefs.edit().putInt("db_seed_version", currentTargetVersion).apply()
                }
            } catch (e: Throwable) {
                Log.e("SamAiApplication", "Database seeding non-blocking error", e)
            }
        }
    }

    private var imageLoaderInstance: ImageLoader? = null

    override fun newImageLoader(): ImageLoader {
        return imageLoaderInstance ?: try {
            ImageLoader.Builder(this)
                .memoryCache {
                    MemoryCache.Builder(this)
                        .maxSizePercent(0.25)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(cacheDir.resolve("image_cache"))
                        .maxSizeBytes(50L * 1024 * 1024)
                        .build()
                }
                .bitmapConfig(Bitmap.Config.ARGB_8888)
                .allowHardware(true)
                .respectCacheHeaders(false)
                .crossfade(true)
                .build().also {
                    imageLoaderInstance = it
                }
        } catch (e: Throwable) {
            Log.e("SamAiApplication", "Error creating custom ImageLoader, using default", e)
            ImageLoader.Builder(this).build().also { imageLoaderInstance = it }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try {
            imageLoaderInstance?.memoryCache?.trimMemory(level)
            if (level >= TRIM_MEMORY_BACKGROUND) {
                SmartTranslationCache.autoPrune()
            }
        } catch (_: Throwable) {
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        try {
            imageLoaderInstance?.memoryCache?.clear()
            SmartTranslationCache.onLowMemory()
        } catch (_: Throwable) {
        }
    }
}
