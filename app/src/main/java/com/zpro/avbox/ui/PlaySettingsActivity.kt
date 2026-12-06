package com.zpro.avbox.ui

import android.content.Context
import android.content.Intent
import com.zpro.avbox.ui.theme.enableTransparentEdgeToEdge
import androidx.compose.ui.platform.ComposeView
import com.zpro.avbox.R
import com.zpro.avbox.ui.base.BaseActivity
import com.zpro.avbox.ui.components.SheetHostScaffold
import com.zpro.avbox.ui.page.PlaySettingsScreen
import com.zpro.avbox.ui.theme.AVBoxTheme

class PlaySettingsActivity : BaseActivity() {

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, PlaySettingsActivity::class.java))
        }
    }

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun hideSysBar() {
    }

    override fun init() {
        enableTransparentEdgeToEdge()
        findViewById<ComposeView>(R.id.compose_view).setContent {
            AVBoxTheme {
                // 该页有确认弹窗，同样需要采样层才能做磨砂背景
                SheetHostScaffold {
                    PlaySettingsScreen(onNavigateBack = { finish() })
                }
            }
        }
    }
}
