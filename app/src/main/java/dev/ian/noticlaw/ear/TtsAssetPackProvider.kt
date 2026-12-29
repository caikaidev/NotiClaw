package dev.ian.noticlaw.ear

import android.content.Context
import android.content.res.AssetManager
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsModelPackSpec
import timber.log.Timber
import java.io.File

/**
 * Resolved, verified TTS model asset location ready for sherpa-onnx initialization.
 */
sealed interface ResolvedTtsModel {
    val spec: TtsModelPackSpec
    val sourceLabel: String

    /**
     * Loaded directly from Android [AssetManager] (e.g. bundled APK assets or Google Play
     * Asset Delivery `install-time` asset pack) without copying to filesDir or requiring INTERNET.
     */
    data class AssetPack(
        override val spec: TtsModelPackSpec,
        val assetManager: AssetManager,
        val modelAssetPath: String,
        val voicesAssetPath: String,
        val tokensAssetPath: String,
        val lexiconAssetPath: String
    ) : ResolvedTtsModel {
        override val sourceLabel: String = "asset_pack"
    }

    /**
     * Loaded from verified local app-private storage (downloaded or SAF-imported).
     */
    data class LocalFiles(
        override val spec: TtsModelPackSpec,
        val directory: File,
        val modelFile: File,
        val voicesFile: File,
        val tokensFile: File,
        val lexiconFile: File,
        val totalSizeBytes: Long,
        val manifestSha256: String
    ) : ResolvedTtsModel {
        override val sourceLabel: String = "local_storage"
    }
}

/**
 * Reserved abstraction for offline Play Asset Delivery (`install-time` asset pack)
 * and APK-bundled TTS voice packs.
 *
 * Google Play `install-time` asset packs mount directly into Android's [AssetManager],
 * so implementing Play delivery later only requires adding the asset-pack module in
 * Gradle without changing runtime loading or requiring the INTERNET permission.
 */
interface TtsModelAssetSource {
    /** Returns a verified [ResolvedTtsModel.AssetPack] if the pack is bundled in assets/PAD. */
    fun resolveBundledPack(spec: TtsModelPackSpec): ResolvedTtsModel.AssetPack?

    /** True when a Play Asset Delivery backend is integrated (false in self-use build). */
    fun isPlayAssetDeliveryIntegrated(): Boolean = false
}

/**
 * Default [TtsModelAssetSource] backed by Android's [AssetManager].
 *
 * Expected layout for bundled or PAD `install-time` packs:
 * - `assets/tts/<packId>/<modelFileName>`
 * - `assets/tts/<packId>/<voicesFileName>`
 * - `assets/tts/<packId>/<tokensFileName>`
 * - `assets/tts/<packId>/lexicon-en-us.txt` OR `assets/tts/shared/lexicon-en-us.txt`
 */
class AndroidAssetManagerTtsSource(context: Context) : TtsModelAssetSource {
    private val assetManager: AssetManager = context.applicationContext.assets

    override fun resolveBundledPack(spec: TtsModelPackSpec): ResolvedTtsModel.AssetPack? {
        val packDir = "${EarTtsCatalog.ASSET_PACK_ROOT}/${spec.packId}"
        val packEntries = runCatching { assetManager.list(packDir)?.toSet().orEmpty() }
            .onFailure { Timber.d(it, "event=tts_asset_pack_probe_failed dir=%s", packDir) }
            .getOrDefault(emptySet())

        if (
            spec.modelFileName !in packEntries ||
            spec.voicesFileName !in packEntries ||
            spec.tokensFileName !in packEntries
        ) {
            return null
        }

        val lexiconName = EarTtsCatalog.US_ENGLISH_LEXICON.fileName
        val lexiconAssetPath = when {
            lexiconName in packEntries -> "$packDir/$lexiconName"
            else -> {
                val sharedDir = "${EarTtsCatalog.ASSET_PACK_ROOT}/${EarTtsCatalog.SHARED_ASSET_DIR}"
                val sharedEntries = runCatching { assetManager.list(sharedDir)?.toSet().orEmpty() }
                    .getOrDefault(emptySet())
                if (lexiconName in sharedEntries) "$sharedDir/$lexiconName" else return null
            }
        }

        return ResolvedTtsModel.AssetPack(
            spec = spec,
            assetManager = assetManager,
            modelAssetPath = "$packDir/${spec.modelFileName}",
            voicesAssetPath = "$packDir/${spec.voicesFileName}",
            tokensAssetPath = "$packDir/${spec.tokensFileName}",
            lexiconAssetPath = lexiconAssetPath
        )
    }
}
