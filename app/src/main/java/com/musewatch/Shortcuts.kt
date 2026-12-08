package com.musewatch

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.media.MediaMetadataRetriever
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject
import java.io.File

/** The avatar's face and name for the watch-face complication and the tile. */
object MuseFace {
    private const val SIZE = 128

    fun file(ctx: Context) = File(ctx.filesDir, "avatar/face.png")

    fun name(ctx: Context): String = try {
        JSONObject(File(ctx.filesDir, "avatar/avatar.json").readText()).optString("name").ifBlank { "Muse" }
    } catch (e: Exception) {
        "Muse"
    }

    fun bitmap(ctx: Context): Bitmap? = file(ctx).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /** Crop the face out of the idle clip's first frame, then tell the shortcuts to redraw. */
    fun refresh(ctx: Context, idleClip: String) {
        val frame = MediaMetadataRetriever().run {
            try {
                setDataSource(idleClip)
                getFrameAtTime(0)
            } catch (e: Exception) {
                null
            } finally {
                release()
            }
        } ?: return
        // Avatars are framed head-and-shoulders: the face sits in the upper middle.
        val side = frame.width * 7 / 12
        val left = (frame.width - side) / 2
        val top = (frame.height * 3 / 8 - side / 2).coerceIn(0, frame.height - side)
        val square = Bitmap.createScaledBitmap(Bitmap.createBitmap(frame, left, top, side, side), SIZE, SIZE, true)
        val face = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888) // round, transparent outside
        Canvas(face).drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        })
        val out = file(ctx)
        File(out.path + ".part").outputStream().use { face.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(out.path + ".part").renameTo(out)
        ComplicationDataSourceUpdateRequester.create(ctx, ComponentName(ctx, MuseComplicationService::class.java))
            .requestUpdateAll()
        TileService.getUpdater(ctx).requestUpdate(MuseTileService::class.java)
    }

    /** Opens Muse already listening, like holding the home key. */
    fun listen(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** Watch-face complication: the avatar's face (or a mic), tap to talk. */
class MuseComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        data(request.complicationType)

    override fun getPreviewData(type: ComplicationType): ComplicationData? = data(type)

    private fun data(type: ComplicationType): ComplicationData? {
        val tap = MuseFace.listen(this)
        val name = MuseFace.name(this)
        val description = PlainComplicationText.Builder("Falar com a $name").build()
        val mic = MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_muse)).build()
        val face = MuseFace.bitmap(this)
        return when (type) {
            ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(
                if (face != null) SmallImage.Builder(Icon.createWithBitmap(face), SmallImageType.PHOTO).build()
                else SmallImage.Builder(Icon.createWithResource(this, R.drawable.ic_muse), SmallImageType.ICON).build(),
                description,
            ).setTapAction(tap).build()
            ComplicationType.MONOCHROMATIC_IMAGE ->
                MonochromaticImageComplicationData.Builder(mic, description).setTapAction(tap).build()
            ComplicationType.SHORT_TEXT ->
                ShortTextComplicationData.Builder(PlainComplicationText.Builder(name).build(), description)
                    .setMonochromaticImage(mic).setTapAction(tap).build()
            else -> null
        }
    }
}

/** Tile: the avatar's face and "Toque para falar". */
class MuseTileService : TileService() {
    private fun version() = MuseFace.file(this).lastModified().toString()

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val open = ModifiersBuilders.Clickable.Builder().setId("talk").setOnClick(
            ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .addKeyToExtraMapping(MainActivity.EXTRA_LISTEN, ActionBuilders.booleanExtra(true))
                    .build(),
            ).build(),
        ).build()
        val column = LayoutElementBuilders.Column.Builder()
        if (MuseFace.file(this).exists()) {
            column.addContent(
                LayoutElementBuilders.Image.Builder().setResourceId("face").setWidth(dp(110f)).setHeight(dp(110f)).build(),
            )
            column.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(8f)).build())
        }
        column.addContent(text(MuseFace.name(this), 18f))
        column.addContent(text("Toque para falar", 13f))
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(androidx.wear.protolayout.DimensionBuilders.expand())
            .setHeight(androidx.wear.protolayout.DimensionBuilders.expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open).build())
            .addContent(column.build())
            .build()
        return Futures.immediateFuture(
            TileBuilders.Tile.Builder().setResourcesVersion(version())
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root)).build(),
        )
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> {
        val resources = ResourceBuilders.Resources.Builder().setVersion(version())
        val png = MuseFace.file(this).takeIf { it.exists() }?.readBytes()
        if (png != null) {
            resources.addIdToImageMapping("face", ResourceBuilders.ImageResource.Builder().setInlineResource(
                ResourceBuilders.InlineImageResource.Builder().setData(png).setWidthPx(128).setHeightPx(128)
                    .setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED) // encoded PNG
                    .build(),
            ).build())
        }
        return Futures.immediateFuture(resources.build())
    }

    private fun text(value: String, size: Float) = LayoutElementBuilders.Text.Builder().setText(value)
        .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(0xFFFFFFFF.toInt())).build())
        .build()
}
