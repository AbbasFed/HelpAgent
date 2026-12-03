package edu.aub.helpagent.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import edu.aub.helpagent.core.data.Contact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mapsforge.core.graphics.Style
import org.mapsforge.core.model.LatLong
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.overlay.Circle
import org.mapsforge.map.layer.overlay.FixedPixelCircle
import org.mapsforge.map.layer.renderer.TileRendererLayer
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes
import java.io.File

/**
 * A real street map, drawn on the phone from OpenStreetMap data shipped with the app
 * (assets/maps/lebanon.map, Mapsforge format): streets with names, buildings, shops, hospitals,
 * pharmacies. No network is ever used. Returns false (and draws nothing) when the map file is
 * not in this build, so the caller can show the simple offline sketch instead.
 */
object StreetMapData {
    const val ASSET = "maps/lebanon.map"

    fun available(context: Context): Boolean = runCatching { context.assets.openFd(ASSET).use { true } }.getOrDefault(false)

    /** Mapsforge reads a real file: copied out of the app once (about 44 MB), reused after that. */
    suspend fun file(context: Context): File? = withContext(Dispatchers.IO) {
        runCatching {
            val out = File(context.filesDir, "maps/lebanon.map")
            val size = context.assets.openFd(ASSET).use { it.length }
            if (!out.exists() || out.length() != size) {
                out.parentFile?.mkdirs()
                val tmp = File(out.path + ".part")
                context.assets.open(ASSET).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
                tmp.renameTo(out)
            }
            out
        }.getOrNull()
    }
}

@Composable
fun StreetMap(lat: Double, lng: Double, accuracyM: Double?, help: List<Contact>, modifier: Modifier = Modifier, recenter: Int = 0, onUnavailable: @Composable () -> Unit) {
    val context = LocalContext.current
    val file by produceState<File?>(null, context) { value = StreetMapData.file(context) }
    val f = file
    if (f == null) { onUnavailable(); return }
    remember { AndroidGraphicFactory.createInstance(context.applicationContext as android.app.Application) }
    val gf = AndroidGraphicFactory.INSTANCE

    fun paint(color: Int, style: Style, width: Float = 0f) = gf.createPaint().apply { this.color = color; setStyle(style); if (width > 0) strokeWidth = width }

    val mapView = remember(f) {
        MapView(context).apply {
            isClickable = true
            // The map keeps its own drags and pinches; the screen around it does not scroll instead.
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
            mapScaleBar.isVisible = true
            setBuiltInZoomControls(true)
            val cache = AndroidUtil.createTileCache(context, "streetmap", model.displayModel.tileSize, 1f, model.frameBufferModel.overdrawFactor)
            val layer = TileRendererLayer(cache, MapFile(f), model.mapViewPosition, gf)
            layer.setXmlRenderTheme(MapsforgeThemes.DEFAULT)
            layerManager.layers.add(layer)
            setZoomLevel(16)
        }
    }
    DisposableEffect(mapView) { onDispose { mapView.destroyAll() } }

    AndroidView({ mapView }, modifier) { mv ->
        val here = LatLong(lat, lng)
        val layers = mv.layerManager.layers
        // Keep the street layer (first); redraw the markers on top for the current position.
        while (layers.size() > 1) layers.remove(layers.size() - 1)
        help.forEach { h ->
            layers.add(FixedPixelCircle(LatLong(h.lat, h.lng), 11f, paint(0xFFC62828.toInt(), Style.FILL), paint(0xFFFFFFFF.toInt(), Style.STROKE, 4f)))
        }
        accuracyM?.let { a -> layers.add(Circle(here, a.toFloat(), paint(0x331565C0, Style.FILL), paint(0x991565C0.toInt(), Style.STROKE, 3f))) }
        layers.add(FixedPixelCircle(here, 12f, paint(0xFF1565C0.toInt(), Style.FILL), paint(0xFFFFFFFF.toInt(), Style.STROKE, 5f)))
        // Centre on the person when the position changes or "Back to me" is pressed, not while they look around.
        val key = here to recenter
        if (mv.tag != key) { mv.setCenter(here); mv.tag = key }
    }
}
