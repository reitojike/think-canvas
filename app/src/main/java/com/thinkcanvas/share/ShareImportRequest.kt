package com.thinkcanvas.share

import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.canvas.WorldPoint
import com.thinkcanvas.canvas.isCanonicalUuid
import com.thinkcanvas.image.ImageAsset
import com.thinkcanvas.image.ImageDecodePolicy
import java.util.UUID

/** Only the ordinary text sharing contract is admitted. The body stays unchanged. */
fun sharedPlainText(action: String?, mime: String?, extra: Any?): String? =
    if (action == "android.intent.action.SEND" && mime == "text/plain" && extra is CharSequence)
        extra.toString().takeUnless { it.isBlank() } else null

data class ShareImportRequest(
    val requestId: String = UUID.randomUUID().toString(),
    val elementId: String = UUID.randomUUID().toString(),
    val text: String = "",
    val destinationId: Long? = null,
    val position: WorldPoint? = null,
    val image: ImageAsset? = null,
    val imageElement: ImageElement? = null,
) {
    init {
        UUID.fromString(requestId)
        UUID.fromString(elementId)
        if (image == null) {
            require(text.isNotBlank() && imageElement == null)
            require(position == null || destinationId != null &&
                position.x.isFinite() && position.y.isFinite())
        } else {
            require(text.isEmpty() && position == null && isCanonicalUuid(elementId))
            require(isCanonicalUuid(image.assetId) &&
                ImageDecodePolicy.validSource(image.intrinsicWidth, image.intrinsicHeight))
            require(imageElement == null || destinationId != null && imageElement.id == elementId &&
                imageElement.assetId == image.assetId && imageElement.intrinsicWidth == image.intrinsicWidth &&
                imageElement.intrinsicHeight == image.intrinsicHeight && imageElement.altText.isEmpty())
        }
    }

    val accepted: Boolean get() = position != null || imageElement != null

    fun element(): TextElement {
        check(image == null)
        val point = checkNotNull(position)
        return TextElement(id = elementId, text = text, x = point.x, y = point.y)
    }
}

enum class ShareImportPhase { LOADING, EMPTY, DEFERRED, PREVIEW, PICKER, OPENING, ACCEPTED, SAVING, FAILED }

data class ShareImportState(
    val phase: ShareImportPhase = ShareImportPhase.LOADING,
    val request: ShareImportRequest? = null,
    val writing: Boolean = false,
    val restoredUncertain: Boolean = false,
) {
    val blocksCanvas: Boolean get() = writing && phase == ShareImportPhase.EMPTY || phase in setOf(ShareImportPhase.PREVIEW,
        ShareImportPhase.PICKER, ShareImportPhase.OPENING, ShareImportPhase.ACCEPTED,
        ShareImportPhase.SAVING, ShareImportPhase.FAILED)
}
