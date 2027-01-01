package com.clusternav.android.ui.vault

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.text.format.Formatter
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.vault.DocumentVault
import com.clusternav.android.vault.VaultDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import kotlin.math.max

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultDocumentViewer(
    vault: DocumentVault,
    documentId: String,
    isSceneActive: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val state by vault.state.collectAsStateWithLifecycle()
    val docs by vault.documents.collectAsStateWithLifecycle()
    val doc = if (isSceneActive && state == DocumentVault.State.UNLOCKED) {
        docs.firstOrNull { it.id == documentId }
    } else {
        null
    }

    val pdfLock = remember(documentId) { Any() }
    val viewerState = remember(documentId) {
        object {
            var disposed = false
            var pdfBytes: ByteArray? = null
            var version: Int = 0
        }
    }
    var imageBitmap by remember(documentId) { mutableStateOf<ImageBitmap?>(null) }
    var pdfPageCount by remember(documentId) { mutableIntStateOf(0) }
    var pdfPageIndex by remember(documentId) { mutableIntStateOf(0) }
    var pdfVersion by remember(documentId) { mutableIntStateOf(0) }
    var pdfSizeBytes by remember(documentId) { mutableStateOf<Int?>(null) }
    var problem by remember(documentId) { mutableStateOf<String?>(null) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    BackHandler(onBack = onBack)

    DisposableEffect(view, documentId) {
        val window = view.context.findActivity()?.window
        val priorFlags = window?.attributes?.flags ?: 0
        val hadSecure = (priorFlags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        val hadKeepScreenOn = (priorFlags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            imageBitmap = null
            synchronized(pdfLock) {
                viewerState.disposed = true
                viewerState.pdfBytes?.fill(0)
                viewerState.pdfBytes = null
                viewerState.version += 1
            }
            if (!hadSecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (!hadKeepScreenOn) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(doc?.id, isSceneActive, state) {
        problem = null
        if (doc == null) {
            imageBitmap = null
            val nextVersion = synchronized(pdfLock) {
                viewerState.pdfBytes?.fill(0)
                viewerState.pdfBytes = null
                viewerState.version += 1
                viewerState.version
            }
            pdfVersion = nextVersion
            pdfPageCount = 0
            pdfPageIndex = 0
            pdfSizeBytes = null
            return@LaunchedEffect
        }
        try {
            if (doc.contentType == VaultDocument.ContentType.IMAGE) {
                val decoded = withContext(Dispatchers.IO) {
                    val bytes = vault.open(doc.id)
                    try {
                        decodeSampledImageBitmap(bytes, maxDim = 2048)
                    } finally {
                        bytes.fill(0)
                    }
                }
                if (decoded == null) {
                    problem = "The image is damaged."
                } else {
                    imageBitmap = decoded
                }
            } else {
                val loadOutcome = withContext(Dispatchers.IO) {
                    val bytes = vault.open(doc.id)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val active = currentCoroutineContext().isActive
                        val nextVersion = synchronized(pdfLock) {
                            if (!active || viewerState.disposed) {
                                bytes.fill(0)
                                null
                            } else {
                                viewerState.pdfBytes?.fill(0)
                                viewerState.pdfBytes = bytes
                                viewerState.version += 1
                                viewerState.version
                            }
                        }
                        nextVersion to null
                    } else {
                        val size = bytes.size
                        bytes.fill(0)
                        val nextVersion = synchronized(pdfLock) {
                            viewerState.pdfBytes?.fill(0)
                            viewerState.pdfBytes = null
                            viewerState.version += 1
                            viewerState.version
                        }
                        nextVersion to size
                    }
                }
                val (nextVersion, legacySizeBytes) = loadOutcome
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    pdfSizeBytes = null
                    pdfPageIndex = 0
                    if (nextVersion != null) pdfVersion = nextVersion
                } else {
                    pdfSizeBytes = legacySizeBytes
                    pdfPageCount = 0
                    if (nextVersion != null) pdfVersion = nextVersion
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = "The document isn't available. Unlock the vault and try again."
        }
    }

    LaunchedEffect(pdfVersion, pdfPageIndex) {
        val currentRef = synchronized(pdfLock) {
            if (viewerState.disposed || viewerState.version != pdfVersion) null else viewerState.pdfBytes
        } ?: return@LaunchedEffect
        val expectedVersion = pdfVersion
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val rendered = withContext(Dispatchers.Default) {
                val copy = synchronized(pdfLock) {
                    if (viewerState.disposed || viewerState.pdfBytes !== currentRef) return@withContext null
                    currentRef.copyOf()
                }
                try {
                    renderPdfPageInMemory(copy, pageIndex = pdfPageIndex)
                } finally {
                    copy.fill(0)
                }
            }
            val stillCurrent = synchronized(pdfLock) {
                !viewerState.disposed && viewerState.version == expectedVersion && viewerState.pdfBytes === currentRef
            }
            if (!stillCurrent) {
                rendered?.first?.recycle()
                return@LaunchedEffect
            }
            if (rendered != null) {
                problem = null
                imageBitmap = rendered.first.asImageBitmap()
                pdfPageCount = rendered.second
                scale = 1f
                offsetX = 0f
                offsetY = 0f
                vault.touch()
            } else {
                problem = "This page can't be displayed."
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(doc?.title ?: "Documents") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        if (doc == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .background(MaterialTheme.colorScheme.background)
            )
        } else if (imageBitmap != null) {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                vault.touch()
                                val next = (scale * zoom).coerceIn(1f, 5f)
                                scale = next
                                if (next > 1f) {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                } else {
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = imageBitmap!!,
                        contentDescription = doc.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offsetX,
                                translationY = offsetY
                            )
                    )
                }
                if (pdfPageCount > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { if (pdfPageIndex > 0) pdfPageIndex -= 1 },
                            enabled = pdfPageIndex > 0
                        ) {
                            Text("Previous")
                        }
                        Text("Page ${pdfPageIndex + 1} of $pdfPageCount")
                        TextButton(
                            onClick = { if (pdfPageIndex < pdfPageCount - 1) pdfPageIndex += 1 },
                            enabled = pdfPageIndex < pdfPageCount - 1
                        ) {
                            Text("Next")
                        }
                    }
                }
            }
        } else if (problem != null) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(problem!!)
            }
        } else if (pdfSizeBytes != null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(doc.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Encrypted PDF (${Formatter.formatShortFileSize(context, pdfSizeBytes!!.toLong())})",
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    "Verified in memory only. ClusterNav does not write decrypted PDF copies to disk or share them with external apps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Box(modifier = Modifier.fillMaxSize().padding(padding))
        }
    }
}

private fun decodeSampledImageBitmap(bytes: ByteArray, maxDim: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth / (sample * 2), bounds.outHeight / (sample * 2)) >= maxDim) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
}

private fun renderPdfPageInMemory(bytes: ByteArray, pageIndex: Int): Pair<Bitmap, Int>? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || bytes.isEmpty()) return null
    var rawFd: FileDescriptor? = null
    var pfd: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    return try {
        val fd = Os.memfd_create("vault-pdf", 0)
        rawFd = fd
        var written = 0
        while (written < bytes.size) {
            val count = Os.write(fd, bytes, written, bytes.size - written)
            if (count <= 0) return null
            written += count
        }
        Os.lseek(fd, 0L, OsConstants.SEEK_SET)
        val dup = ParcelFileDescriptor.dup(fd)
        pfd = dup
        val pdf = PdfRenderer(dup)
        renderer = pdf
        if (pdf.pageCount <= 0) return null
        val safeIndex = pageIndex.coerceIn(0, pdf.pageCount - 1)
        pdf.openPage(safeIndex).use { page ->
            val maxDim = 2048f
            val baseScale = minOf(2f, maxDim / maxOf(page.width, page.height).toFloat().coerceAtLeast(1f))
            val width = (page.width * baseScale).toInt().coerceAtLeast(1)
            val height = (page.height * baseScale).toInt().coerceAtLeast(1)
            val out = createBitmap(width, height, Bitmap.Config.ARGB_8888)
            out.eraseColor(Color.WHITE)
            page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            out to pdf.pageCount
        }
    } catch (_: Exception) {
        null
    } finally {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        if (rawFd != null) runCatching { Os.close(rawFd) }
    }
}
