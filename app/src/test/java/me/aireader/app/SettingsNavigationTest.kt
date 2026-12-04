package me.aireader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsNavigationTest {
    @Test fun fontAndLanguageFollowAppearanceOnSettingsHome() {
        assertEquals(listOf("大模型 API 配置", "夜间模式", "字体设置", "语言", "快捷阅读通知", "阅读历史与对话记录", "关于"),
            settingsHomeDestinations.map { it.title })
        assertFalse(settingsHomeDestinations.contains(SettingsDestination.HISTORY_LIST))
        assertFalse(settingsHomeDestinations.any { it.title.contains("网络稳定性") })
    }

    @Test fun apiEditorReturnsThroughList() {
        assertEquals(SettingsDestination.API_LIST, SettingsDestination.API_EDIT.parent())
        assertEquals(SettingsDestination.HOME, SettingsDestination.API_LIST.parent())
    }

    @Test fun historyReturnsToDataManagementWhenOpenedFromSettings() {
        assertEquals(SettingsDestination.HISTORY_LIST, SettingsDestination.HISTORY_DETAIL.parent())
        assertEquals(SettingsDestination.HISTORY_DATA, SettingsDestination.HISTORY_LIST.parent())
        assertEquals(SettingsDestination.HOME, SettingsDestination.HISTORY_DATA.parent())
    }

    @Test fun themeAndAboutReturnHomeWithoutCycle() {
        assertEquals(SettingsDestination.HOME, SettingsDestination.APPEARANCE.parent())
        assertEquals(SettingsDestination.HOME, SettingsDestination.LANGUAGE.parent())
        assertEquals(SettingsDestination.HOME, SettingsDestination.QUICK_READ.parent())
        assertEquals(SettingsDestination.HOME, SettingsDestination.ABOUT.parent())
        assertNull(SettingsDestination.HOME.parent())
    }
}
