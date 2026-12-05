package com.moni.pocketmed.inference

import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.core.device.DeviceInfo

sealed interface LoadResult {
    data object Ok : LoadResult
    data object NoModel : LoadResult
    data class LowRam(val haveGb: Double, val needGb: Double) : LoadResult
    data class WrongChip(val required: String, val have: String) : LoadResult
    data class Failed(val message: String) : LoadResult
}

/** Picks the active installed model and loads it if it is not already loaded. */
object ModelLoader {

    suspend fun ensureLoaded(c: AppContainer, force: Boolean = false): LoadResult {
        val s = c.settings.current()
        val installed = c.models.installed.value
        val model = c.models.get(s.activeModelId)
            ?: installed.firstOrNull { it.meta.medical }
            ?: installed.firstOrNull()
            ?: return LoadResult.NoModel
        c.engine.ready?.let { if (it.model.id == model.id) return LoadResult.Ok }

        val dev = DeviceInfo.snapshot(c.app)
        val spec = model.spec
        if (!force && spec?.requiredSoc != null && !dev.soc.contains(spec.requiredSoc.removePrefix("Tensor ").trim(), true)) {
            return LoadResult.WrongChip(spec.requiredSoc, dev.soc)
        }
        // Physical RAM only. "Virtual RAM"/swap is deliberately not counted.
        val need = spec?.minRamGb ?: (model.file.length() / 1e9 * 1.6)
        if (!force && dev.totalRamGb < need) return LoadResult.LowRam(dev.totalRamGb, need)

        if (s.activeModelId != model.id) c.settings.update { it.copy(activeModelId = model.id) }
        c.engine.load(model, s, dev)
        return when (val st = c.engine.state.value) {
            is EngineState.Ready -> LoadResult.Ok
            is EngineState.Failed -> LoadResult.Failed(st.message)
            else -> LoadResult.Failed("Model did not load")
        }
    }
}
