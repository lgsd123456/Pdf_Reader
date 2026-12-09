package com.example.pdfreader.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Build
import android.speech.tts.TextToSpeech
import android.util.LruCache
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.pdfreader.data.BooksRepository
import com.example.pdfreader.data.SettingsRepository
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Page slice lists per book URI and pair-swap setting, kept in memory so reopening a book skips the scan. */
private val sliceCache = ConcurrentHashMap<String, List<PageSlice>>()

/** PDF pages 1-7 are unpaired front matter in the provided book; paired spreads start at page 8. */
private const val PAIR_SWAP_START_INDEX = 7
private const val SLICE_PROGRESS_BATCH_SIZE = 8

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
fun ReaderScreen(
    repo: BooksRepository,
    settings: SettingsRepository,
    bookId: Long,
    onBack: () -> Unit
) {
    val book by repo.book(bookId).collectAsState(initial = null)
    val state = rememberLazyListState()
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var speaking by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val zoom by settings.zoom.collectAsState()
    val darkMode by settings.darkMode.collectAsState()
    val fullScreen by settings.fullScreen.collectAsState()
    val pagedMode by settings.pagedMode.collectAsState()
    var overlayVisible by remember(fullScreen) { mutableStateOf(false) }
    var optionsMenuExpanded by remember { mutableStateOf(false) }
    var boxWidthPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val view = LocalView.current
    val scrollX = rememberScrollState()
    val pageColorFilter = remember(darkMode) {
        if (!darkMode) return@remember null
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    DisposableEffect(fullScreen) {
        val activity = context as? Activity
        if (activity != null) {
            val controller = WindowInsetsControllerCompat(activity.window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullScreen) {
                if (Build.VERSION.SDK_INT >= 28) {
                    val lp = activity.window.attributes
                    lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    activity.window.attributes = lp
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    activity.window.isStatusBarContrastEnforced = false
                    activity.window.isNavigationBarContrastEnforced = false
                }
                val previousStatus = activity.window.statusBarColor
                val previousNav = activity.window.navigationBarColor
                activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
                activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                controller.hide(WindowInsetsCompat.Type.systemBars())
                @Suppress("DEPRECATION")
                activity.window.decorView.systemUiVisibility =
                    (android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                            or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
                onDispose {
                    activity.window.statusBarColor = previousStatus
                    activity.window.navigationBarColor = previousNav
                }
            } else {
                if (Build.VERSION.SDK_INT >= 28) {
                    val lp = activity.window.attributes
                    lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    activity.window.attributes = lp
                }
                controller.show(WindowInsetsCompat.Type.systemBars())
                WindowCompat.setDecorFitsSystemWindows(activity.window, true)
                @Suppress("DEPRECATION")
                activity.window.decorView.systemUiVisibility = 0
                onDispose { }
            }
        } else {
            onDispose { }
        }
    }

    if (book == null) {
        TopAppBar(title = { Text("正在加载") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) }
        })
        return
    }
    val uri = Uri.parse(book!!.uri)
    var usePairSwap by remember(bookId) {
        mutableStateOf(settings.pairSwapForBook(bookId))
    }
    val togglePairSwap = {
        val enabled = !usePairSwap
        usePairSwap = enabled
        settings.setPairSwapForBook(bookId, enabled)
    }
    val resolver = context.contentResolver
    val renderHandleState = produceState<PdfRenderHandle?>(initialValue = null, key1 = uri) {
        value = withContext(Dispatchers.IO) {
            val pfd = resolver.openFileDescriptor(uri, "r") ?: return@withContext null
            PdfRenderHandle(pfd, PdfRenderer(pfd))
        }
    }
    val renderHandle = renderHandleState.value
    val renderer = renderHandle?.renderer
    val renderMutex = remember(uri) { Mutex() }
    val pageCache = remember(uri) { PageRenderCache() }
    DisposableEffect(renderHandle) {
        val handle = renderHandle
        onDispose {
            if (handle != null) {
                // Close off the main thread, after any in-flight page render releases renderMutex.
                // PdfRenderer.close() throws IllegalStateException while a page is still open.
                CoroutineScope(Dispatchers.IO).launch {
                    renderMutex.withLock {
                        handle.renderer.close()
                    }
                    handle.pfd.close()
                }
            }
        }
    }
    // Each reading page is one PDF page, or one half of a landscape spread.
    val slicesState = produceState<List<PageSlice>>(initialValue = emptyList(), key1 = renderer, key2 = usePairSwap) {
        if (renderer == null) {
            value = emptyList()
        } else {
            val key = "$uri|$usePairSwap"
            val cached = sliceCache[key]
            if (cached != null) {
                value = cached
            } else {
                val built = buildPageSlices(renderer, renderMutex, usePairSwap) { partial ->
                    value = partial
                }
                value = built
                if (built.isNotEmpty()) sliceCache[key] = built
            }
        }
    }
    val slices = slicesState.value
    val pageCount = slices.size
    val currentIndex = state.firstVisibleItemIndex
    LaunchedEffect(currentIndex, pageCount) {
        if (pageCount > 0) repo.updateLastPage(bookId, currentIndex, pageCount)
    }
    var doc by remember(uri) { mutableStateOf<PDDocument?>(null) }
    DisposableEffect(uri) {
        onDispose {
            doc?.close()
            doc = null
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            tts?.stop()
            tts?.shutdown()
            doc?.close()
            doc = null
        }
    }

    LaunchedEffect(fullScreen, overlayVisible, optionsMenuExpanded) {
        if (fullScreen && overlayVisible && !optionsMenuExpanded) {
            delay(2500)
            overlayVisible = false
        }
    }

    val enableZoom = zoom > 1.001f
    val toggleSpeech: () -> Unit = {
        if (speaking) {
            speaking = false
            tts?.stop()
        } else {
            speaking = true
            // Text is read from the whole PDF page that contains the current slice.
            val pdfPage = (slices.getOrNull(currentIndex)?.pageIndex ?: 0) + 1
            scope.launch {
                val engine = ensureTts(context, tts)
                tts = engine
                val d = doc ?: loadPdfTextDocument(context, uri).also { doc = it }
                if (d == null) {
                    speaking = false
                } else {
                    speakCurrentPage(engine, d, pdfPage)
                }
            }
        }
    }

    Scaffold(
        contentWindowInsets = if (fullScreen) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
        topBar = {
            if (!fullScreen) {
                TopAppBar(
                    title = { Text(book!!.title) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) }
                    },
                    actions = {
                        ReaderOptionsMenu(
                            expanded = optionsMenuExpanded,
                            onExpandedChange = { optionsMenuExpanded = it },
                            fullScreen = fullScreen,
                            pagedMode = pagedMode,
                            pairSwap = usePairSwap,
                            showPairSwap = true,
                            zoom = zoom,
                            darkMode = darkMode,
                            speaking = speaking,
                            onToggleFullScreen = { settings.toggleFullScreen() },
                            onTogglePagedMode = { settings.togglePagedMode() },
                            onTogglePairSwap = togglePairSwap,
                            onZoomOut = { settings.setZoom(zoom - 0.25f) },
                            onZoomIn = { settings.setZoom(zoom + 0.25f) },
                            onToggleDarkMode = { settings.toggleDarkMode() },
                            onToggleSpeech = toggleSpeech
                        )
                    }
                )
            }
        }
    ) { padding ->
        val contentPaddingModifier = if (fullScreen) Modifier else Modifier.padding(padding)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .onSizeChanged { boxWidthPx = it.width }
                .pointerInput(fullScreen, pagedMode, pageCount) {
                    detectTapGestures(
                        onTap = { offset ->
                            if (pagedMode && pageCount > 0) {
                                // Right to left book: the left side goes to the next page, the right side to the previous one.
                                val edge = boxWidthPx / 3
                                when {
                                    offset.x < edge -> scope.launch {
                                        state.animateScrollToItem((state.firstVisibleItemIndex + 1).coerceAtMost(pageCount - 1))
                                    }
                                    offset.x > boxWidthPx - edge -> scope.launch {
                                        state.animateScrollToItem((state.firstVisibleItemIndex - 1).coerceAtLeast(0))
                                    }
                                    fullScreen -> overlayVisible = !overlayVisible
                                }
                            } else if (fullScreen) {
                                overlayVisible = !overlayVisible
                            }
                        }
                    )
                }
                .then(contentPaddingModifier)
        ) {
            val viewportWidthDp = maxWidth

            if (pagedMode) {
                // One page fills the viewport; readers move through pages with vertical scrolling.
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = state,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    items(slices) { slice ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(maxHeight)
                        ) {
                            PagedPage(
                                renderer = renderer,
                                slice = slice,
                                renderMutex = renderMutex,
                                cache = pageCache,
                                viewportWidthDp = viewportWidthDp,
                                zoom = zoom,
                                colorFilter = pageColorFilter
                            )
                        }
                    }
                }
            } else {
                val contentWidthDp = if (enableZoom) viewportWidthDp * zoom else viewportWidthDp
                val targetWidthPx = with(density) { contentWidthDp.roundToPx().coerceIn(360, 2200) }

                // Reversed scrolling keeps offset 0 at the right edge, where reading starts.
                LaunchedEffect(enableZoom) {
                    scrollX.scrollTo(0)
                }

                Box(modifier = if (enableZoom) Modifier.horizontalScroll(scrollX, reverseScrolling = true) else Modifier) {
                    LazyColumn(
                        modifier = Modifier.width(contentWidthDp),
                        state = state,
                        contentPadding = if (fullScreen) PaddingValues(0.dp) else PaddingValues(8.dp)
                    ) {
                        items(slices) { slice ->
                            val initial = pageCache.getBitmap(slice.cacheKey(targetWidthPx))
                            val bitmapState = produceState<Bitmap?>(initialValue = initial, key1 = slice, key2 = targetWidthPx) {
                                value = renderPageBitmap(renderer, slice, renderMutex, targetWidthPx, pageCache)
                            }
                            val bmp = bitmapState.value
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxWidth(),
                                    contentScale = ContentScale.FillWidth,
                                    colorFilter = pageColorFilter
                                )
                            }
                        }
                    }
                }
            }

            if (pageCount > 0) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                    tonalElevation = 1.dp
                ) {
                    Text(
                        text = "${currentIndex + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (fullScreen && overlayVisible) {
                Box(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    ReaderOptionsMenu(
                        expanded = optionsMenuExpanded,
                        onExpandedChange = { optionsMenuExpanded = it },
                        fullScreen = fullScreen,
                        pagedMode = pagedMode,
                        pairSwap = usePairSwap,
                        showPairSwap = true,
                        zoom = zoom,
                        darkMode = darkMode,
                        speaking = speaking,
                        onToggleFullScreen = { settings.toggleFullScreen() },
                        onTogglePagedMode = { settings.togglePagedMode() },
                        onTogglePairSwap = togglePairSwap,
                        onZoomOut = { settings.setZoom(zoom - 0.25f) },
                        onZoomIn = { settings.setZoom(zoom + 0.25f) },
                        onToggleDarkMode = { settings.toggleDarkMode() },
                        onToggleSpeech = toggleSpeech
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderOptionsMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    fullScreen: Boolean,
    pagedMode: Boolean,
    pairSwap: Boolean,
    showPairSwap: Boolean,
    zoom: Float,
    darkMode: Boolean,
    speaking: Boolean,
    onToggleFullScreen: () -> Unit,
    onTogglePagedMode: () -> Unit,
    onTogglePairSwap: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onToggleDarkMode: () -> Unit,
    onToggleSpeech: () -> Unit
) {
    Box {
        IconButton(onClick = { onExpandedChange(true) }) {
            Icon(Icons.Default.MoreVert, contentDescription = "更多选项")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            DropdownMenuItem(
                text = { Text(if (fullScreen) "退出全屏" else "进入全屏") },
                leadingIcon = {
                    Icon(if (fullScreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, null)
                },
                onClick = { onExpandedChange(false); onToggleFullScreen() }
            )
            DropdownMenuItem(
                text = { Text(if (pagedMode) "切换为连续滚动" else "切换为逐页阅读") },
                leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                onClick = { onExpandedChange(false); onTogglePagedMode() }
            )
            DropdownMenuItem(
                text = {
                    Text(
                        if (showPairSwap) {
                            if (pairSwap) "关闭相邻页序互换" else "开启相邻页序互换"
                        } else {
                            "页序互换（本书自动修正）"
                        }
                    )
                },
                leadingIcon = { Icon(Icons.Default.SwapHoriz, null) },
                enabled = showPairSwap,
                onClick = { onExpandedChange(false); onTogglePairSwap() }
            )
            DropdownMenuItem(
                text = { Text("缩小（${(zoom * 100).toInt()}%）") },
                leadingIcon = { Icon(Icons.Default.ZoomOut, null) },
                onClick = { onExpandedChange(false); onZoomOut() }
            )
            DropdownMenuItem(
                text = { Text("放大（${(zoom * 100).toInt()}%）") },
                leadingIcon = { Icon(Icons.Default.ZoomIn, null) },
                onClick = { onExpandedChange(false); onZoomIn() }
            )
            DropdownMenuItem(
                text = { Text(if (darkMode) "关闭反色" else "开启反色") },
                leadingIcon = {
                    Icon(if (darkMode) Icons.Default.LightMode else Icons.Default.DarkMode, null)
                },
                onClick = { onExpandedChange(false); onToggleDarkMode() }
            )
            DropdownMenuItem(
                text = { Text(if (speaking) "停止朗读" else "朗读当前页") },
                leadingIcon = {
                    Icon(if (speaking) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                },
                onClick = { onExpandedChange(false); onToggleSpeech() }
            )
        }
    }
}

private data class PdfRenderHandle(val pfd: ParcelFileDescriptor, val renderer: PdfRenderer)

/** Which part of a PDF page a reading page shows. Landscape pages are book spreads with two pages side by side. */
private enum class PagePart(val xStart: Float, val xEnd: Float) {
    FULL(0f, 1f),
    RIGHT(0.5f, 1f),
    LEFT(0f, 0.5f)
}

private data class PageSlice(val pageIndex: Int, val part: PagePart) {
    fun cacheKey(widthPx: Int): String = "$pageIndex:${part.name}:$widthPx"
}

/**
 * Holds content bounds and rendered bitmaps for one open document.
 * Bitmaps are limited to a quarter of the app heap, least recently used first.
 */
private class PageRenderCache {
    val bounds = ConcurrentHashMap<PageSlice, RectF>()
    private val bitmaps = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 4).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun getBitmap(key: String): Bitmap? = bitmaps.get(key)

    fun putBitmap(key: String, bitmap: Bitmap) {
        bitmaps.put(key, bitmap)
    }
}

/**
 * Splits each landscape PDF page into two reading pages, right half first.
 * The book reads right to left, so the right half of a spread is the earlier page.
 * Portrait pages stay as one reading page. The renderer lock is taken per page, so page rendering
 * can run between the checks.
 */
private suspend fun buildPageSlices(
    renderer: PdfRenderer,
    renderMutex: Mutex,
    pairSwap: Boolean,
    onProgress: suspend (List<PageSlice>) -> Unit
): List<PageSlice> {
    return withContext(Dispatchers.IO) {
        try {
            val count = renderer.pageCount
            val order = (0 until count).toMutableList()
            if (pairSwap) {
                var i = PAIR_SWAP_START_INDEX
                while (i + 1 < count) {
                    java.util.Collections.swap(order, i, i + 1)
                    i += 2
                }
            }

            val result = ArrayList<PageSlice>(count)
            for ((position, pdfIndex) in order.withIndex()) {
                val landscape = renderMutex.withLock {
                    val page = renderer.openPage(pdfIndex)
                    try {
                        page.width > page.height
                    } finally {
                        page.close()
                    }
                }
                if (landscape) {
                    result += PageSlice(pdfIndex, PagePart.RIGHT)
                    result += PageSlice(pdfIndex, PagePart.LEFT)
                } else {
                    result += PageSlice(pdfIndex, PagePart.FULL)
                }

                // Publish the first page immediately, then update in small batches while scanning.
                if (position == 0 || (position + 1) % SLICE_PROGRESS_BATCH_SIZE == 0 || position == count - 1) {
                    val snapshot = result.toList()
                    withContext(Dispatchers.Main.immediate) {
                        onProgress(snapshot)
                    }
                }
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            // The renderer was closed while the scan was running.
            emptyList()
        }
    }
}

@Composable
private fun PagedPage(
    renderer: PdfRenderer?,
    slice: PageSlice,
    renderMutex: Mutex,
    cache: PageRenderCache,
    viewportWidthDp: Dp,
    zoom: Float,
    colorFilter: ColorFilter?
) {
    val density = LocalDensity.current
    val zoomed = zoom > 1.001f
    val contentWidthDp = if (zoomed) viewportWidthDp * zoom else viewportWidthDp
    val targetWidthPx = with(density) { contentWidthDp.roundToPx().coerceIn(360, 2200) }
    val initial = cache.getBitmap(slice.cacheKey(targetWidthPx))
    val bitmapState = produceState<Bitmap?>(initialValue = initial, renderer, slice, targetWidthPx) {
        value = renderPageBitmap(renderer, slice, renderMutex, targetWidthPx, cache)
    }
    val bmp = bitmapState.value ?: return
    val horizontalState = rememberScrollState()
    val verticalState = rememberScrollState()

    if (!zoomed) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(horizontalState, reverseScrolling = true)
                .verticalScroll(verticalState)
        ) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.width(contentWidthDp),
                contentScale = ContentScale.FillWidth,
                colorFilter = colorFilter
            )
        }
    }
}

private const val INK_LUMA_THRESHOLD = 200

/**
 * Returns the content area of one part of a page, as fractions of the full page size.
 * The page is rendered at a small size, and only the columns of [part] are measured.
 * Must run while the page is open.
 */
private fun detectContentBounds(page: PdfRenderer.Page, part: PagePart): RectF {
    val probeWidth = 120
    val probeHeight = (page.height * probeWidth / page.width.toFloat()).toInt().coerceAtLeast(1)
    val probe = Bitmap.createBitmap(probeWidth, probeHeight, Bitmap.Config.ARGB_8888)
    val fallback = RectF(part.xStart, 0f, part.xEnd, 1f)
    try {
        page.render(probe, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        // One bulk copy instead of a native call per pixel.
        val pixels = IntArray(probeWidth * probeHeight)
        probe.getPixels(pixels, 0, probeWidth, 0, 0, probeWidth, probeHeight)

        val xFrom = (part.xStart * probeWidth).toInt()
        val xTo = (part.xEnd * probeWidth).toInt()
        var minX = xTo
        var minY = probeHeight
        var maxX = -1
        var maxY = -1
        for (y in 0 until probeHeight) {
            val row = y * probeWidth
            for (x in xFrom until xTo) {
                val c = pixels[row + x]
                val luma = (android.graphics.Color.red(c) * 299 +
                        android.graphics.Color.green(c) * 587 +
                        android.graphics.Color.blue(c) * 114) / 1000
                if (luma < INK_LUMA_THRESHOLD) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return fallback
        // Keep a small margin so glyphs at the edge are not clipped. Stay inside the part.
        val padX = probeWidth * 0.02f
        val padY = probeHeight * 0.02f
        val bounds = RectF(
            ((minX - padX) / probeWidth).coerceIn(part.xStart, part.xEnd),
            ((minY - padY) / probeHeight).coerceIn(0f, 1f),
            ((maxX + 1 + padX) / probeWidth).coerceIn(part.xStart, part.xEnd),
            ((maxY + 1 + padY) / probeHeight).coerceIn(0f, 1f)
        )
        // Ignore implausibly small content areas (for example a single stray mark).
        val partWidth = part.xEnd - part.xStart
        return if (bounds.width() < 0.2f * partWidth || bounds.height() < 0.2f) fallback else bounds
    } finally {
        probe.recycle()
    }
}

private suspend fun renderPageBitmap(
    renderer: PdfRenderer?,
    slice: PageSlice,
    renderMutex: Mutex,
    targetWidthPx: Int,
    cache: PageRenderCache
): Bitmap? {
    if (renderer == null) return null
    val key = slice.cacheKey(targetWidthPx)
    cache.getBitmap(key)?.let { return it }
    return withContext(Dispatchers.IO) {
        renderMutex.withLock {
            // Another request may have rendered this page while this one waited for the lock.
            cache.getBitmap(key)?.let { return@withLock it }
            // The renderer may have been closed by a dispose that ran before this request acquired the lock.
            val page = try {
                renderer.openPage(slice.pageIndex)
            } catch (e: IllegalStateException) {
                return@withLock null
            }
            try {
                val bounds = cache.bounds[slice] ?: detectContentBounds(page, slice.part).also {
                    cache.bounds[slice] = it
                }
                val pageW = page.width.toFloat()
                val pageH = page.height.toFloat()
                val cropLeft = bounds.left * pageW
                val cropTop = bounds.top * pageH
                val cropW = bounds.width() * pageW
                val cropH = bounds.height() * pageH
                // Render only the cropped area, scaled so its width equals targetWidthPx.
                val scale = targetWidthPx / cropW
                val targetHeightPx = (cropH * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(targetWidthPx, targetHeightPx, Bitmap.Config.ARGB_8888)
                val matrix = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(-cropLeft * scale, -cropTop * scale)
                }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.putBitmap(key, bitmap)
                bitmap
            } finally {
                page.close()
            }
        }
    }
}

private fun speakCurrentPage(tts: TextToSpeech, doc: PDDocument?, page: Int) {
    if (doc == null) return
    val stripper = PDFTextStripper()
    stripper.startPage = page
    stripper.endPage = page
    val text = stripper.getText(doc).take(6000)
    if (text.isNotBlank()) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "page_$page")
    }
}

private suspend fun loadPdfTextDocument(context: Context, uri: Uri): PDDocument? {
    return withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)
        context.contentResolver.openInputStream(uri)?.use { input ->
            PDDocument.load(input)
        }
    }
}

private suspend fun ensureTts(context: Context, current: TextToSpeech?): TextToSpeech {
    if (current != null) return current
    return withContext(Dispatchers.Main) {
        suspendCoroutine { cont ->
            var engine: TextToSpeech? = null
            engine = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) cont.resume(engine!!)
            }
        }
    }
}
