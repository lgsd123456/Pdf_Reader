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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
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
import com.example.pdfreader.data.Bookmark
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
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.github.houbb.opencc4j.util.ZhConverterUtil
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
    var reflowTextMode by remember(bookId) {
        mutableStateOf(settings.reflowTextForBook(bookId))
    }
    var simplifiedChinese by remember(bookId) {
        mutableStateOf(settings.simplifiedChineseForBook(bookId))
    }
    val toggleSimplifiedChinese = {
        simplifiedChinese = !simplifiedChinese
        settings.setSimplifiedChineseForBook(bookId, simplifiedChinese)
    }
    val toggleReflowTextMode = {
        reflowTextMode = !reflowTextMode
        settings.setReflowTextForBook(bookId, reflowTextMode)
    }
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
    val bookmarks by repo.bookmarks(bookId).collectAsState(initial = emptyList())
    var showBookmarksDialog by remember(bookId) { mutableStateOf(false) }
    var showCorrectionDialog by remember(bookId) { mutableStateOf(false) }
    var correctionPageIndex by remember(bookId) { mutableStateOf(0) }
    var correctionText by remember(bookId) { mutableStateOf("") }
    var correctionError by remember(bookId) { mutableStateOf<String?>(null) }
    var showPageJumpDialog by remember(bookId) { mutableStateOf(false) }
    var pageJumpInput by remember(bookId) { mutableStateOf("") }
    var usePairSwap by remember(bookId) {
        mutableStateOf(settings.pairSwapForBook(bookId))
    }
    val togglePairSwap = {
        val enabled = !usePairSwap
        usePairSwap = enabled
        settings.setPairSwapForBook(bookId, enabled)
    }
    val resolver = context.contentResolver
    var rendererLoadFailed by remember(uri) { mutableStateOf(false) }
    val renderHandleState = produceState<PdfRenderHandle?>(initialValue = null, key1 = uri) {
        val openedHandle = withContext(Dispatchers.IO) {
            var pfd: ParcelFileDescriptor? = null
            try {
                val openedPfd = resolver.openFileDescriptor(uri, "r") ?: return@withContext null
                pfd = openedPfd
                PdfRenderHandle(openedPfd, PdfRenderer(openedPfd))
            } catch (e: java.io.IOException) {
                runCatching { pfd?.close() }
                null
            } catch (e: SecurityException) {
                runCatching { pfd?.close() }
                null
            } catch (e: IllegalArgumentException) {
                runCatching { pfd?.close() }
                null
            } catch (e: IllegalStateException) {
                runCatching { pfd?.close() }
                null
            }
        }
        value = openedHandle
        rendererLoadFailed = openedHandle == null
    }
    val renderHandle = renderHandleState.value
    val renderer = renderHandle?.renderer
    val renderMutex = remember(uri) { Mutex() }
    val textMutex = remember(uri) { Mutex() }
    val pageCache = remember(uri) { PageRenderCache() }
    LaunchedEffect(reflowTextMode) {
        if (reflowTextMode) pageCache.clearBitmaps()
    }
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
    var pageSlicesReady by remember(renderer, usePairSwap) { mutableStateOf(false) }
    val slicesState = produceState<List<PageSlice>>(initialValue = emptyList(), key1 = renderer, key2 = usePairSwap) {
        if (renderer == null) {
            value = emptyList()
        } else {
            val key = "$uri|$usePairSwap"
            val cached = sliceCache[key]
            if (cached != null) {
                value = cached
                pageSlicesReady = true
            } else {
                val built = buildPageSlices(renderer, renderMutex, usePairSwap) { partial ->
                    value = partial
                }
                value = built
                if (built.isNotEmpty()) sliceCache[key] = built
                pageSlicesReady = built.isNotEmpty()
            }
        }
    }
    val slices = slicesState.value
    val pageCount = slices.size
    var readingPositionRestored by remember(bookId) { mutableStateOf(false) }
    LaunchedEffect(book?.lastOpenedPage, pageSlicesReady, pageCount) {
        val loadedBook = book
        if (!readingPositionRestored && loadedBook != null && pageSlicesReady && pageCount > 0) {
            val savedIndex = loadedBook.lastOpenedPage.coerceIn(0, pageCount - 1)
            state.scrollToItem(savedIndex)
            readingPositionRestored = true
        }
    }
    val currentIndex = state.firstVisibleItemIndex
    LaunchedEffect(currentIndex, pageCount, pageSlicesReady, readingPositionRestored) {
        if (pageSlicesReady && readingPositionRestored && pageCount > 0) {
            repo.updateLastPage(bookId, currentIndex.coerceIn(0, pageCount - 1), pageCount)
        }
    }
    var doc by remember(uri) { mutableStateOf<PDDocument?>(null) }
    LaunchedEffect(uri, reflowTextMode) {
        if (reflowTextMode && doc == null) {
            doc = loadPdfTextDocument(context, uri)
        }
    }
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

    val editCurrentText: () -> Unit = {
        val slice = slices.getOrNull(currentIndex)
        if (slice != null && slice.part == PagePart.FULL) {
            scope.launch {
                val textDocument = doc ?: loadPdfTextDocument(context, uri).also { doc = it }
                val savedCorrection = repo.pageTextCorrection(bookId, slice.pageIndex)
                val initialText = savedCorrection ?: if (textDocument != null) {
                    withContext(Dispatchers.IO) {
                        textMutex.withLock { extractPageTextInReadingLines(textDocument, slice.pageIndex) }
                    }
                } else {
                    ""
                }
                correctionPageIndex = slice.pageIndex
                correctionText = initialText
                correctionError = if (textDocument == null) "无法读取此页文字层。" else null
                showCorrectionDialog = true
            }
        }
    }
    val addCurrentBookmark: () -> Unit = {
        scope.launch {
            repo.addBookmark(bookId, currentIndex, "第 ${currentIndex + 1} 页")
        }
    }
    val openPageJump: () -> Unit = {
        pageJumpInput = (currentIndex + 1).toString()
        showPageJumpDialog = true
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
                            reflowTextMode = reflowTextMode,
                            simplifiedChinese = simplifiedChinese,
                            pairSwap = usePairSwap,
                            showPairSwap = true,
                            zoom = zoom,
                            darkMode = darkMode,
                            speaking = speaking,
                            onToggleFullScreen = { settings.toggleFullScreen() },
                            onTogglePagedMode = { settings.togglePagedMode() },
                            onToggleReflowTextMode = toggleReflowTextMode,
                            onToggleSimplifiedChinese = toggleSimplifiedChinese,
                            onTogglePairSwap = togglePairSwap,
                            onZoomOut = { settings.setZoom(zoom - 0.25f) },
                            onZoomIn = { settings.setZoom(zoom + 0.25f) },
                            onToggleDarkMode = { settings.toggleDarkMode() },
                            onToggleSpeech = toggleSpeech,
                            onAddBookmark = addCurrentBookmark,
                            onShowBookmarks = { showBookmarksDialog = true },
                            onEditCurrentText = editCurrentText,
                            onJumpToPage = openPageJump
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

            if (reflowTextMode) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = state,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    items(slices) { slice ->
                        ReflowedTextPage(
                            document = doc,
                            slice = slice,
                            textMutex = textMutex,
                            repository = repo,
                            bookId = bookId,
                            simplifiedChinese = simplifiedChinese
                        )
                    }
                }
            } else if (pagedMode) {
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
                            ProgressivePageImage(
                                renderer = renderer,
                                slice = slice,
                                renderMutex = renderMutex,
                                cache = pageCache,
                                targetWidthPx = targetWidthPx,
                                modifier = Modifier.fillMaxWidth(),
                                contentScale = ContentScale.FillWidth,
                                colorFilter = pageColorFilter
                            )
                        }
                    }
                }
            }

            if (rendererLoadFailed) {
                Surface(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp
                ) {
                    Text(
                        text = "无法打开此 PDF。文件可能已移动或删除，请返回书架重新导入。",
                        modifier = Modifier.padding(20.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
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
                        reflowTextMode = reflowTextMode,
                        simplifiedChinese = simplifiedChinese,
                        pairSwap = usePairSwap,
                        showPairSwap = true,
                        zoom = zoom,
                        darkMode = darkMode,
                        speaking = speaking,
                        onToggleFullScreen = { settings.toggleFullScreen() },
                        onTogglePagedMode = { settings.togglePagedMode() },
                        onToggleReflowTextMode = toggleReflowTextMode,
                        onToggleSimplifiedChinese = toggleSimplifiedChinese,
                        onTogglePairSwap = togglePairSwap,
                        onZoomOut = { settings.setZoom(zoom - 0.25f) },
                        onZoomIn = { settings.setZoom(zoom + 0.25f) },
                        onToggleDarkMode = { settings.toggleDarkMode() },
                        onToggleSpeech = toggleSpeech,
                        onAddBookmark = addCurrentBookmark,
                        onShowBookmarks = { showBookmarksDialog = true },
                        onEditCurrentText = editCurrentText,
                        onJumpToPage = openPageJump
                    )
                }
            }
        }
    }

    if (showBookmarksDialog) {
        AlertDialog(
            onDismissRequest = { showBookmarksDialog = false },
            title = { Text("书签") },
            text = {
                if (bookmarks.isEmpty()) {
                    Text("还没有书签")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(bookmarks, key = { it.id }) { bookmark ->
                            androidx.compose.foundation.layout.Column {
                                TextButton(onClick = {
                                    showBookmarksDialog = false
                                    scope.launch {
                                        if (pageCount > 0) state.animateScrollToItem(bookmark.pageIndex.coerceIn(0, pageCount - 1))
                                    }
                                }) {
                                    Text("${bookmark.label}  (${bookmark.pageIndex + 1})")
                                }
                                TextButton(onClick = {
                                    scope.launch { repo.deleteBookmark(bookId, bookmark.id) }
                                }) {
                                    Text("删除书签")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBookmarksDialog = false }) { Text("关闭") }
            }
        )
    }

    if (showPageJumpDialog) {
        AlertDialog(
            onDismissRequest = { showPageJumpDialog = false },
            title = { Text("跳转到页码") },
            text = {
                OutlinedTextField(
                    value = pageJumpInput,
                    onValueChange = { pageJumpInput = it.filter(Char::isDigit) },
                    label = { Text("页码（1–$pageCount）") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = pageJumpInput.toIntOrNull()
                    if (target != null && target in 1..pageCount) {
                        showPageJumpDialog = false
                        scope.launch { state.animateScrollToItem(target - 1) }
                    }
                }) { Text("跳转") }
            },
            dismissButton = {
                TextButton(onClick = { showPageJumpDialog = false }) { Text("取消") }
            }
        )
    }

    if (showCorrectionDialog) {
        AlertDialog(
            onDismissRequest = { showCorrectionDialog = false },
            title = { Text("校正第 ${correctionPageIndex + 1} 个 PDF 页面的文字") },
            text = {
                androidx.compose.foundation.layout.Column {
                    correctionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    OutlinedTextField(
                        value = correctionText,
                        onValueChange = { correctionText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 10,
                        maxLines = 18,
                        label = { Text("修改 OCR 识别结果") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        repo.savePageTextCorrection(bookId, correctionPageIndex, correctionText)
                        showCorrectionDialog = false
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = {
                        scope.launch {
                            repo.deletePageTextCorrection(bookId, correctionPageIndex)
                            showCorrectionDialog = false
                        }
                    }) { Text("恢复 OCR") }
                    TextButton(onClick = { showCorrectionDialog = false }) { Text("取消") }
                }
            }
        )
    }
}

@Composable
private fun ReflowedTextPage(
    document: PDDocument?,
    slice: PageSlice,
    textMutex: Mutex,
    repository: BooksRepository,
    bookId: Long,
    simplifiedChinese: Boolean
) {
    val correction by repository.observePageTextCorrection(bookId, slice.pageIndex).collectAsState(initial = null)
    val pageText = produceState<String?>(initialValue = null, document, slice, textMutex) {
        value = when {
            slice.part != PagePart.FULL -> "横版跨页暂不支持文字重排，请切回原始页面阅读。"
            document == null -> null
            else -> withContext(Dispatchers.IO) {
                textMutex.withLock {
                    extractPageTextInReadingLines(document, slice.pageIndex)
                }
            }
        }
    }
    val rawText = correction?.text ?: pageText.value
    val displayedText = produceState<String?>(null, rawText, simplifiedChinese) {
        value = if (rawText == null || !simplifiedChinese) {
            rawText
        } else {
            withContext(Dispatchers.Default) { ZhConverterUtil.toSimple(rawText) }
        }
    }
    Text(
        text = displayedText.value ?: "正在加载文字…",
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 28.dp),
        style = MaterialTheme.typography.bodyLarge
    )
}

/** Rebuilds visual lines from character coordinates instead of trusting OCR newlines.
 * PDFBox often emits every vertically typeset Chinese glyph as a separate text line.
 */
private class CoordinateTextStripper : PDFTextStripper() {
    val positions = mutableListOf<TextPosition>()

    override fun processTextPosition(text: TextPosition) {
        val unicode = text.unicode
        if (!unicode.isNullOrBlank()) positions += text
        super.processTextPosition(text)
    }
}

private data class PositionedLine(var coordinate: Float, val glyphs: MutableList<TextPosition>, var count: Int = 1)

private fun groupPositions(
    positions: List<TextPosition>,
    coordinate: (TextPosition) -> Float
): List<PositionedLine> {
    val groups = mutableListOf<PositionedLine>()
    for (position in positions.sortedBy(coordinate)) {
        val value = coordinate(position)
        val tolerance = maxOf(2f, position.fontSizeInPt * 0.4f)
        val match = groups.minByOrNull { kotlin.math.abs(it.coordinate - value) }
            ?.takeIf { kotlin.math.abs(it.coordinate - value) <= tolerance }
        if (match != null) {
            match.glyphs.add(position)
            match.coordinate = (match.coordinate * match.count + value) / (match.count + 1)
            match.count += 1
        } else {
            groups += PositionedLine(value, mutableListOf(position))
        }
    }
    return groups
}

private fun TextPosition.isPunctuationGlyph(): Boolean {
    val value = unicode?.trim().orEmpty()
    if (value.isEmpty()) return true
    return value.codePoints().allMatch { codePoint ->
        val type = Character.getType(codePoint)
        type == Character.CONNECTOR_PUNCTUATION.toInt() ||
                type == Character.DASH_PUNCTUATION.toInt() ||
                type == Character.START_PUNCTUATION.toInt() ||
                type == Character.END_PUNCTUATION.toInt() ||
                type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.OTHER_PUNCTUATION.toInt()
    }
}

/** Extracts visual rows from a page. Vertical columns are read right-to-left and top-to-bottom,
 * then each column becomes one horizontal row. Horizontal text pages retain normal line ordering. */
private fun extractPageTextInReadingLines(document: PDDocument, pageIndex: Int): String {
    val stripper = CoordinateTextStripper().apply {
        startPage = pageIndex + 1
        endPage = pageIndex + 1
        sortByPosition = false
    }
    stripper.getText(document)
    val positions = stripper.positions.filter { it.unicode?.isNotBlank() == true }
    if (positions.isEmpty()) return "此页没有可提取的文字。可能是纯图片页面，请切回原始页面阅读。"

    val xColumns = groupPositions(positions) { it.x + it.width / 2f }
    val yLines = groupPositions(positions) { it.y + it.height / 2f }
    val verticalLayout = xColumns.size < yLines.size
    val lines = if (verticalLayout) {
        val textColumns = xColumns.filter { column -> column.glyphs.any { !it.isPunctuationGlyph() } }
        val punctuationColumns = xColumns.filter { column -> column.glyphs.all { it.isPunctuationGlyph() } }
        // Some OCR layers place vertical punctuation just outside its text column. Reattach those
        // marks to the nearest real column; sorting by y below restores their inline position.
        for (punctuationColumn in punctuationColumns) {
            val nearestTextColumn = textColumns.minByOrNull {
                kotlin.math.abs(it.coordinate - punctuationColumn.coordinate)
            }
            if (nearestTextColumn != null) nearestTextColumn.glyphs.addAll(punctuationColumn.glyphs)
        }
        textColumns.sortedByDescending { it.coordinate }.map { column ->
            column.glyphs.sortedBy { it.y }.joinToString("") { it.unicode.orEmpty() }.trim()
        }
    } else {
        yLines.sortedBy { it.coordinate }.map { line ->
            line.glyphs.sortedBy { it.x }.joinToString("") { it.unicode.orEmpty() }.trim()
        }
    }.filter { it.isNotEmpty() }

    return if (lines.isEmpty()) {
        "此页没有可提取的文字。可能是纯图片页面，请切回原始页面阅读。"
    } else {
        lines.joinToString("\n")
    }
}


@Composable
private fun ReaderOptionsMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    fullScreen: Boolean,
    pagedMode: Boolean,
    reflowTextMode: Boolean,
    simplifiedChinese: Boolean,
    pairSwap: Boolean,
    showPairSwap: Boolean,
    zoom: Float,
    darkMode: Boolean,
    speaking: Boolean,
    onToggleFullScreen: () -> Unit,
    onTogglePagedMode: () -> Unit,
    onToggleReflowTextMode: () -> Unit,
    onToggleSimplifiedChinese: () -> Unit,
    onTogglePairSwap: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onToggleDarkMode: () -> Unit,
    onToggleSpeech: () -> Unit,
    onAddBookmark: () -> Unit,
    onShowBookmarks: () -> Unit,
    onEditCurrentText: () -> Unit,
    onJumpToPage: () -> Unit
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
                text = { Text(if (reflowTextMode) "显示原始页面" else "横排文字（OCR重排）") },
                leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                onClick = { onExpandedChange(false); onToggleReflowTextMode() }
            )
            if (reflowTextMode) {
                DropdownMenuItem(
                    text = { Text(if (simplifiedChinese) "显示繁体中文" else "显示简体中文") },
                    leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                    onClick = { onExpandedChange(false); onToggleSimplifiedChinese() }
                )
            }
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
                text = { Text("跳转到页码") },
                leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                onClick = { onExpandedChange(false); onJumpToPage() }
            )
            DropdownMenuItem(
                text = { Text("添加当前页书签") },
                leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                onClick = { onExpandedChange(false); onAddBookmark() }
            )
            DropdownMenuItem(
                text = { Text("查看书签") },
                leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                onClick = { onExpandedChange(false); onShowBookmarks() }
            )
            if (reflowTextMode) {
                DropdownMenuItem(
                    text = { Text("校正当前页 OCR 文字") },
                    leadingIcon = { Icon(Icons.Default.MenuBook, null) },
                    onClick = { onExpandedChange(false); onEditCurrentText() }
                )
            }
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
    private val maxBitmapBytes = minOf(Runtime.getRuntime().maxMemory() / 10, 24L * 1024L * 1024L).toInt()
    private val bitmaps = object : LruCache<String, Bitmap>(maxBitmapBytes.coerceAtLeast(1)) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun getBitmap(key: String): Bitmap? = bitmaps.get(key)

    fun putBitmap(key: String, bitmap: Bitmap) {
        bitmaps.put(key, bitmap)
    }

    fun clearBitmaps() {
        bitmaps.evictAll()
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

private const val PREVIEW_RENDER_WIDTH_PX = 480

@Composable
private fun ProgressivePageImage(
    renderer: PdfRenderer?,
    slice: PageSlice,
    renderMutex: Mutex,
    cache: PageRenderCache,
    targetWidthPx: Int,
    modifier: Modifier,
    contentScale: ContentScale,
    colorFilter: ColorFilter?
) {
    val previewWidthPx = minOf(targetWidthPx, PREVIEW_RENDER_WIDTH_PX).coerceAtLeast(1)
    val previewKey = slice.cacheKey(previewWidthPx)
    val previewState = produceState<Bitmap?>(cache.getBitmap(previewKey), renderer, slice, previewWidthPx) {
        value = cache.getBitmap(previewKey) ?: renderPageBitmap(renderer, slice, renderMutex, previewWidthPx, cache)
    }
    val preview = previewState.value
    var fullBitmap by remember(renderer, slice, targetWidthPx) {
        mutableStateOf(cache.getBitmap(slice.cacheKey(targetWidthPx)))
    }
    LaunchedEffect(preview, renderer, slice, targetWidthPx) {
        if (preview != null && fullBitmap == null && targetWidthPx > previewWidthPx) {
            fullBitmap = renderPageBitmap(renderer, slice, renderMutex, targetWidthPx, cache)
        } else if (targetWidthPx <= previewWidthPx) {
            fullBitmap = preview
        }
    }
    val bitmap = fullBitmap ?: preview
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = modifier,
            contentScale = contentScale,
            colorFilter = colorFilter
        )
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
    val horizontalState = rememberScrollState()
    val verticalState = rememberScrollState()

    if (!zoomed) {
        ProgressivePageImage(
            renderer = renderer,
            slice = slice,
            renderMutex = renderMutex,
            cache = cache,
            targetWidthPx = targetWidthPx,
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
            ProgressivePageImage(
                renderer = renderer,
                slice = slice,
                renderMutex = renderMutex,
                cache = cache,
                targetWidthPx = targetWidthPx,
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
        try {
            PDFBoxResourceLoader.init(context)
            val scratchDir = java.io.File(context.cacheDir, "pdfbox_scratch").apply { mkdirs() }
            val memorySettings = MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                PDDocument.load(input, memorySettings)
            }
        } catch (e: java.io.IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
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
