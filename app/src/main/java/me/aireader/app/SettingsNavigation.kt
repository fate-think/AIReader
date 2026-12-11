package me.aireader.app

enum class SettingsDestination(val title: String) {
    HOME("设置"),
    API_LIST("大模型 API 配置"),
    API_EDIT("编辑 API 配置"),
    APPEARANCE("夜间模式"),
    FONTS("字体设置"),
    LANGUAGE("语言"),
    QUICK_READ("快捷阅读通知"),
    HISTORY_DATA("阅读历史与对话记录"),
    HISTORY_LIST("阅读历史"),
    HISTORY_DETAIL("历史报告"),
    ABOUT("关于");

    fun parent(): SettingsDestination? = when (this) {
        HOME -> null
        API_LIST, APPEARANCE, FONTS, LANGUAGE, QUICK_READ, HISTORY_DATA, ABOUT -> HOME
        API_EDIT -> API_LIST
        HISTORY_LIST -> HISTORY_DATA
        HISTORY_DETAIL -> HISTORY_LIST
    }
}

val settingsHomeDestinations = listOf(
    SettingsDestination.API_LIST,
    SettingsDestination.APPEARANCE,
    SettingsDestination.FONTS,
    SettingsDestination.LANGUAGE,
    SettingsDestination.QUICK_READ,
    SettingsDestination.HISTORY_DATA,
    SettingsDestination.ABOUT
)
