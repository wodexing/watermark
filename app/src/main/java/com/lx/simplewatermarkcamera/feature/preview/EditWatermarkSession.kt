package com.lx.simplewatermarkcamera.feature.preview

import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import java.time.Instant

internal data class EditWatermarkState(
    val config: WatermarkConfig,
    val metadata: CaptureMetadata,
    val fixedTime: Instant?,
)

internal object EditWatermarkSession {
    @Volatile
    var current: EditWatermarkState? = null
        private set

    fun restore(now: Instant): Pair<WatermarkConfig, CaptureMetadata>? = current?.let { state ->
        state.config to state.metadata.copy(capturedAt = state.fixedTime ?: now)
    }

    fun remember(config: WatermarkConfig, metadata: CaptureMetadata, fixedTime: Instant?) {
        current = EditWatermarkState(config, metadata, fixedTime)
    }

    fun fixedTime(): Instant? = current?.fixedTime
}
