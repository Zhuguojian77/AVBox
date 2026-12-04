package com.zpro.avbox.ui

import androidx.activity.compose.setContent
import com.zpro.avbox.R
import com.zpro.avbox.ui.base.BaseActivity
import com.zpro.avbox.ui.components.SheetHostScaffold
import com.zpro.avbox.ui.theme.AVBoxTheme
import com.zpro.avbox.ui.theme.enableTransparentEdgeToEdge

class SearchActivity : BaseActivity() {

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun hideSysBar() {
    }

    override fun init() {
        enableTransparentEdgeToEdge()
        findViewById<androidx.compose.ui.platform.ComposeView>(R.id.compose_view).setContent {
            AVBoxTheme {
                SheetHostScaffold {
                    SearchScreen()
                }
            }
        }
    }
}
