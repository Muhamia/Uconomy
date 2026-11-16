package com.uconomy.ui.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun SettingsRoute(
    onMenuClick: () -> Unit,
    onNavigateToAutoRecord: () -> Unit,
    onNavigateToAi: () -> Unit,
    onNavigateToCategories: () -> Unit,
) {
    SettingsScreen(
        onMenuClick = onMenuClick,
        onNavigateToAutoRecord = onNavigateToAutoRecord,
        onNavigateToAi = onNavigateToAi,
        onNavigateToCategories = onNavigateToCategories,
    )
}

/**
 * 设置一级页：只放三个入口。
 *
 * 自动记账与 AI 的开关项都收在二级页里（[AutoRecordSettingsScreen] / [AiSettingsScreen]），
 * 一级页因此不持有任何设置状态，只负责跳转。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onMenuClick: () -> Unit,
    onNavigateToAutoRecord: () -> Unit,
    onNavigateToAi: () -> Unit,
    onNavigateToCategories: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            item(key = "auto_record") {
                SettingsNavigationRow(
                    title = "自动记账",
                    supporting = "读取微信/支付宝的支付通知，自动生成待归类账单",
                    onClick = onNavigateToAutoRecord,
                )
                HorizontalDivider()
            }
            item(key = "ai") {
                SettingsNavigationRow(
                    title = "AI",
                    supporting = "AI 对话、漏记提醒与接口配置",
                    onClick = onNavigateToAi,
                )
                HorizontalDivider()
            }
            item(key = "categories") {
                SettingsNavigationRow(
                    title = "分类管理",
                    supporting = "管理支出/收入分类的名称与图标",
                    onClick = onNavigateToCategories,
                )
            }
        }
    }
}
