package dev.ian.noticlaw.ai.local

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AndroidLiteRtEngine(
    private val context: Context,
    private val modelManager: ModelManager
) : LiteRtEngine {
    private val initializationMutex = Mutex()
    private var engine: Engine? = null
    private var initializedModelPath: String? = null

    override val isReady: Boolean
        get() = modelManager.activeModel() != null

    override suspend fun generate(prompt: String): String = withContext(Dispatchers.Default) {
        val localEngine = initializedEngine()
        localEngine.createConversation().use { conversation ->
            conversation.sendMessage(prompt).toString()
        }
    }

    private suspend fun initializedEngine(): Engine {
        val model = modelManager.activeModel()
            ?: error("No compatible local model has been imported.")
        return initializationMutex.withLock {
            engine?.takeIf { initializedModelPath == model.file.absolutePath }?.let { return it }
            engine?.close()
            Engine(
                EngineConfig(
                    modelPath = model.file.absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = context.cacheDir.absolutePath
                )
            ).also {
                it.initialize()
                engine = it
                initializedModelPath = model.file.absolutePath
            }
        }
    }
}
