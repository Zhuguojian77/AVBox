package com.zpro.avbox.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.platform.ComposeView
import com.zpro.avbox.R
import com.zpro.avbox.ui.base.BaseActivity
import com.zpro.avbox.ui.page.OfflineSeriesScreen
import com.zpro.avbox.ui.theme.AVBoxTheme
import com.zpro.avbox.ui.theme.enableTransparentEdgeToEdge

/** 某部剧的缓存集数页（从记录 tab 的缓存卡片进入）。 */
class OfflineSeriesActivity : BaseActivity() {

    companion object {
        private const val EXTRA_GROUP_KEY = "groupKey"

        private const val EXTRA_TITLE = "title"

        fun start(context: Context, groupKey: String, title: String?) {
            context.startActivity(
                Intent(context, OfflineSeriesActivity::class.java)
                    .putExtra(EXTRA_GROUP_KEY, groupKey)
                    .putExtra(EXTRA_TITLE, title),
            )
        }
    }

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun hideSysBar() {
    }

    override fun init() {
        val groupKey = intent?.getStringExtra(EXTRA_GROUP_KEY).orEmpty()
        if (groupKey.isEmpty()) {
            finish()
            return
        }
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        val activity = this
        enableTransparentEdgeToEdge()
        findViewById<ComposeView>(R.id.compose_view).setContent {
            AVBoxTheme {
                OfflineSeriesScreen(
                    groupKey = groupKey,
                    fallbackTitle = title,
                    onNavigateBack = { finish() },
                    onPlay = { key, episodeIndex ->
                        OfflinePlayerActivity.start(activity, key, episodeIndex)
                    },
                )
            }
        }
    }
}
