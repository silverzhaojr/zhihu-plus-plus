/*
 * Zhihu++ - Free & Ad-Free Zhihu client for all platforms.
 * Copyright (C) 2024-2026, zly2006 <i@zly2006.me>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation (version 3 only).
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.github.zly2006.zhihu.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color.BLACK
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.Window
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import com.github.zly2006.zhihu.navigation.NavDestination
import com.github.zly2006.zhihu.nlp.KeywordAnalyzerCore
import com.github.zly2006.zhihu.nlp.KeywordWithWeight
import com.github.zly2006.zhihu.platform.androidSettingsStore
import com.github.zly2006.zhihu.platform.androidUserMessageSink
import com.github.zly2006.zhihu.ui.AndroidArticleNavigationHandoff
import com.github.zly2006.zhihu.ui.subscreens.PREF_VOLUME_KEY_PAGE_TURN
import com.github.zly2006.zhihu.util.clipboardManager
import com.github.zly2006.zhihu.util.luoTianYiUrlLauncher
import com.github.zly2006.zhihu.viewmodel.filter.androidKeywordWeightExtractor
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

class OpenImageDialog(
    context: Context,
    urls: List<String>,
    initialIndex: Int = 0,
) : ComponentDialog(context) {
    constructor(
        context: Context,
        url: String,
    ) : this(context, listOf(url), 0)

    private val imageUrls = urls
        .filter { it.isNotBlank() && !it.startsWith("data") }
        .distinct()
        .ifEmpty { listOf("") }
    private val initialPage = initialIndex.coerceIn(0, imageUrls.lastIndex)

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(true)
        setContentView(
            ComposeView(context).apply {
                setContent {
                    OpenImagePreviewContent(
                        urls = imageUrls,
                        initialIndex = initialPage,
                        onDismiss = { dismiss() },
                        onOpenInBrowser = { imageUrl ->
                            luoTianYiUrlLauncher(context, imageUrl.toUri())
                        },
                    ) { imageUrl, onClick, onLongClick, onPageSwipeEnabledChange ->
                        val imageState = rememberZoomableImageState(rememberZoomableState())
                        LaunchedEffect(imageState) {
                            snapshotFlow { imageState.zoomableState.zoomFraction }
                                .collect { zoomFraction ->
                                    onPageSwipeEnabledChange((zoomFraction ?: 0f) <= 0.01f)
                                }
                        }
                        ZoomableAsyncImage(
                            model = imageUrl,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            state = imageState,
                            onClick = { onClick() },
                            onLongClick = onLongClick,
                        )
                    }
                }
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        window?.setBackgroundDrawable(BLACK.toDrawable())
    }
}

actual suspend fun extractFeedKeywords(
    title: String,
    excerpt: String?,
): List<KeywordWithWeight> = KeywordAnalyzerCore.extractFromFeedWithWeight(
    title = title,
    excerpt = excerpt,
    content = null,
    topN = 10,
    extractor = androidKeywordWeightExtractor,
)

@Composable
actual fun rememberShareActionExecutor(): ShareActionExecutor {
    val context = LocalContext.current
    return remember(context) {
        object : ShareActionExecutor {
            override fun invoke(action: ShareAction, content: NavDestination, shareText: String) {
                if (action == ShareAction.CopyLink) {
                    AndroidArticleNavigationHandoff.markClipboardDestination(content)
                    context.clipboardManager.setPrimaryClip(ClipData.newPlainText("Link", shareText))
                    androidUserMessageSink(context).showShortMessage("已复制链接")
                } else {
                    val shareIntent = Intent().apply {
                        this.action = Intent.ACTION_SEND
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                        if (action == ShareAction.DirectShare) {
                            putExtra(Intent.EXTRA_TITLE, getShareTitle(content))
                        }
                    }
                    context.startActivity(
                        Intent.createChooser(shareIntent, "分享到").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
    }
}

/** 把物理按键转换为翻页命令，并处理翻页键的长按跳转。 */
class PageTurnKeyHandler(
    private val dispatcher: PageTurnDispatcher,
    private val volumeKeyPageTurnEnabled: () -> Boolean,
) {
    private var longPressConsumed = false

    /**
     * @return 返回 null 表示当前按键不归翻页处理；true/false 表示已识别按键的消费结果。
     */
    fun dispatchKeyEvent(event: KeyEvent): Boolean? {
        val command = when (event.keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN -> PageTurnCommand.PageDown
            KeyEvent.KEYCODE_PAGE_UP -> PageTurnCommand.PageUp
            KeyEvent.KEYCODE_VOLUME_DOWN ->
                if (volumeKeyPageTurnEnabled()) PageTurnCommand.PageDown else null
            KeyEvent.KEYCODE_VOLUME_UP ->
                if (volumeKeyPageTurnEnabled()) PageTurnCommand.PageUp else null
            else -> null
        } ?: return null
        if (!dispatcher.hasActiveTarget) return null
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> when {
                event.isLongPress -> {
                    longPressConsumed = true
                    dispatcher.dispatch(
                        if (command == PageTurnCommand.PageDown) {
                            PageTurnCommand.JumpToBottom
                        } else {
                            PageTurnCommand.JumpToTop
                        },
                    )
                }
                event.repeatCount == 0 -> {
                    longPressConsumed = false
                    true
                }
                else -> true
            }
            KeyEvent.ACTION_UP -> {
                val consumed = longPressConsumed || dispatcher.dispatch(command)
                longPressConsumed = false
                consumed
            }
            else -> null
        }
    }
}

@Composable
internal actual fun PlatformDialogPageTurnKeyHandler(dispatcher: PageTurnDispatcher) {
    val view = LocalView.current
    val keyHandler = remember(dispatcher, view) {
        PageTurnKeyHandler(dispatcher) {
            androidSettingsStore(view.context).getBoolean(PREF_VOLUME_KEY_PAGE_TURN, false)
        }
    }
    DisposableEffect(view, dispatcher) {
        val window = view.findDialogWindow() ?: return@DisposableEffect onDispose {}
        val originalCallback = window.callback ?: return@DisposableEffect onDispose {}
        val callback = object : Window.Callback by originalCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                keyHandler.dispatchKeyEvent(event) ?: originalCallback.dispatchKeyEvent(event)
        }
        window.callback = callback
        onDispose {
            if (window.callback === callback) {
                window.callback = originalCallback
            }
        }
    }
}

private fun View.findDialogWindow(): Window? {
    var parent: ViewParent? = parent
    while (parent != null) {
        if (parent is DialogWindowProvider) return parent.window
        parent = parent.parent
    }
    return null
}
