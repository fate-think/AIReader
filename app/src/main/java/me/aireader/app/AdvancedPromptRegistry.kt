package me.aireader.app

/** Stable grouping for built-in prompts; display names remain user-editable. */
enum class PromptGroup(val title: String) {
    COMMON("常用选项 · 信息提取"),
    COMMON_ANALYSIS("常用选项 · 分析总结"),
    ARGUMENT("01 论证类〔哲学·学术〕"),
    NARRATIVE("02 叙事类〔小说·传记〕"),
    EXPLANATION("03 解释类〔科普·知识文章〕"),
    INFORMATION("04 资讯类〔新闻〕"),
    LITERATURE("05 抒情类〔诗歌·散文〕"),
    METHOD("06 方法类〔教程·经验分享〕"),
    GENERAL("07 通用类 〔综合文本·自由阅读〕")
}

data class BuiltInPromptSpec(val id: String, val assetName: String, val group: PromptGroup) {
    val defaultName: String get() = assetName.substringAfterLast('/').removeSuffix(".md")
}

object AdvancedPromptRegistry {
    val entries: List<BuiltInPromptSpec> = listOf(
        BuiltInPromptSpec("builtin.common_analysis.quick_overview", "速览.md", PromptGroup.COMMON_ANALYSIS),
        BuiltInPromptSpec("builtin.common_analysis.three_layer", "三层递进版.md", PromptGroup.COMMON_ANALYSIS),
        BuiltInPromptSpec("builtin.common_analysis.three_questions", "极简三问版.md", PromptGroup.COMMON_ANALYSIS),
        BuiltInPromptSpec("builtin.common_analysis.red_team", "红队批判版.md", PromptGroup.COMMON_ANALYSIS),
        BuiltInPromptSpec("builtin.common_analysis.socratic_questions", "苏格拉底式提问版.md", PromptGroup.COMMON_ANALYSIS),
        BuiltInPromptSpec("builtin.common_analysis.cognitive_update_radar", "认知更新雷达.md", PromptGroup.COMMON_ANALYSIS),
        BuiltInPromptSpec("advanced.argument.A1", "advanced/01 论证类〔哲学·学术〕/A1-原版增强型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A2", "advanced/01 论证类〔哲学·学术〕/A2-第一性原理型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A3", "advanced/01 论证类〔哲学·学术〕/A3-批判性审计型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A4", "advanced/01 论证类〔哲学·学术〕/A4-极致逆向思维型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A5", "advanced/01 论证类〔哲学·学术〕/A5-多智者思想碰撞型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A6", "advanced/01 论证类〔哲学·学术〕/A6-系统思维与长期推演型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A7", "advanced/01 论证类〔哲学·学术〕/A7-认知增量最大化型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.argument.A8", "advanced/01 论证类〔哲学·学术〕/A8-对抗式思维与辩证推演型.md", PromptGroup.ARGUMENT),
        BuiltInPromptSpec("advanced.narrative.N1", "advanced/02 叙事类〔小说·传记〕/N1-综合深度阅读型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N2", "advanced/02 叙事类〔小说·传记〕/N2-人性与心理洞察型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N3", "advanced/02 叙事类〔小说·传记〕/N3-命运、选择与因果型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N4", "advanced/02 叙事类〔小说·传记〕/N4-潜台词与弦外之音型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N5", "advanced/02 叙事类〔小说·传记〕/N5-逆向阅读与反常规解读型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N6", "advanced/02 叙事类〔小说·传记〕/N6-哲学与人生智慧型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N7", "advanced/02 叙事类〔小说·传记〕/N7-叙事解构与文学鉴赏型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N8", "advanced/02 叙事类〔小说·传记〕/N8-社会结构、权力与博弈型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N9", "advanced/02 叙事类〔小说·传记〕/N9-反事实推演与平行命运型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.narrative.N10", "advanced/02 叙事类〔小说·传记〕/N10-认知增量与智慧提炼型.md", PromptGroup.NARRATIVE),
        BuiltInPromptSpec("advanced.explanation.E1", "advanced/03 解释类〔科普·知识文章〕/E1-综合深度阅读型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E2", "advanced/03 解释类〔科普·知识文章〕/E2-第一性原理与本质穿透型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E3", "advanced/03 解释类〔科普·知识文章〕/E3-费曼学习与彻底理解型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E4", "advanced/03 解释类〔科普·知识文章〕/E4-知识结构化与心智模型型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E5", "advanced/03 解释类〔科普·知识文章〕/E5-运行机制与因果链型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E6", "advanced/03 解释类〔科普·知识文章〕/E6-跨学科类比与知识迁移型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E7", "advanced/03 解释类〔科普·知识文章〕/E7-科学怀疑主义与知识边界型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E8", "advanced/03 解释类〔科普·知识文章〕/E8-苏格拉底式追问与认知盲区型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E9", "advanced/03 解释类〔科普·知识文章〕/E9-逆向工程与设计逻辑型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.explanation.E10", "advanced/03 解释类〔科普·知识文章〕/E10-认知增量与心智模型更新型.md", PromptGroup.EXPLANATION),
        BuiltInPromptSpec("advanced.information.I1", "advanced/04 资讯类〔新闻〕/I1-综合深度阅读型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I2", "advanced/04 资讯类〔新闻〕/I2-信息审计与真实性鉴别型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I3", "advanced/04 资讯类〔新闻〕/I3-信号与噪声过滤型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I4", "advanced/04 资讯类〔新闻〕/I4-冰山模型与深层机制型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I5", "advanced/04 资讯类〔新闻〕/I5-利益、激励与博弈分析型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I6", "advanced/04 资讯类〔新闻〕/I6-二阶思考与连锁反应型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I7", "advanced/04 资讯类〔新闻〕/I7-趋势识别与未来情景推演型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I8", "advanced/04 资讯类〔新闻〕/I8-逆向情报与反共识分析型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I9", "advanced/04 资讯类〔新闻〕/I9-历史参照与结构变迁型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.information.I10", "advanced/04 资讯类〔新闻〕/I10-信息增量与决策价值最大化型.md", PromptGroup.INFORMATION),
        BuiltInPromptSpec("advanced.literature.L1", "advanced/05 抒情类〔诗歌·散文〕/L1-综合深度阅读型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L2", "advanced/05 抒情类〔诗歌·散文〕/L2-情感考古与深层情绪型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L3", "advanced/05 抒情类〔诗歌·散文〕/L3-意象、象征与意境型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L4", "advanced/05 抒情类〔诗歌·散文〕/L4-语言美学与表达艺术型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L5", "advanced/05 抒情类〔诗歌·散文〕/L5-弦外之音与不可言说型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L6", "advanced/05 抒情类〔诗歌·散文〕/L6-哲学体悟与生命智慧型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L7", "advanced/05 抒情类〔诗歌·散文〕/L7-逆向审美与情感反转型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L8", "advanced/05 抒情类〔诗歌·散文〕/L8-生命共鸣与自我观照型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L9", "advanced/05 抒情类〔诗歌·散文〕/L9-多重美学与精神视角型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.literature.L10", "advanced/05 抒情类〔诗歌·散文〕/L10-感知增量与精神升华型.md", PromptGroup.LITERATURE),
        BuiltInPromptSpec("advanced.method.M1", "advanced/06 方法类〔教程·经验分享〕/M1-综合深度阅读型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M2", "advanced/06 方法类〔教程·经验分享〕/M2-行动提炼与实践转化型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M3", "advanced/06 方法类〔教程·经验分享〕/M3-第一性原理与方法机制型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M4", "advanced/06 方法类〔教程·经验分享〕/M4-经验审计与伪方法识别型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M5", "advanced/06 方法类〔教程·经验分享〕/M5-极致逆向思维与失败机制型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M6", "advanced/06 方法类〔教程·经验分享〕/M6-方法优化与减法思维型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M7", "advanced/06 方法类〔教程·经验分享〕/M7-情境适配与因人制宜型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M8", "advanced/06 方法类〔教程·经验分享〕/M8-行为设计与知行合一型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M9", "advanced/06 方法类〔教程·经验分享〕/M9-科学实验与反馈迭代型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.method.M10", "advanced/06 方法类〔教程·经验分享〕/M10-能力增量与通用方法论型.md", PromptGroup.METHOD),
        BuiltInPromptSpec("advanced.general.U1", "advanced/07 通用类 〔综合文本·自由阅读〕/U1-通用综合阅读型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U2", "advanced/07 通用类 〔综合文本·自由阅读〕/U2-自适应文本识别型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U3", "advanced/07 通用类 〔综合文本·自由阅读〕/U3-多维棱镜阅读型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U4", "advanced/07 通用类 〔综合文本·自由阅读〕/U4-认知价值最大化型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U5", "advanced/07 通用类 〔综合文本·自由阅读〕/U5-极致智慧与逆向思维型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U6", "advanced/07 通用类 〔综合文本·自由阅读〕/U6-多层次穿透阅读型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U7", "advanced/07 通用类 〔综合文本·自由阅读〕/U7-苏格拉底式对话与开放探索型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U8", "advanced/07 通用类 〔综合文本·自由阅读〕/U8-极简高信息密度型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U9", "advanced/07 通用类 〔综合文本·自由阅读〕/U9-无框架与文本原生阅读型.md", PromptGroup.GENERAL),
        BuiltInPromptSpec("advanced.general.U10", "advanced/07 通用类 〔综合文本·自由阅读〕/U10-元阅读与动态策略型.md", PromptGroup.GENERAL)
    )
    private val byId = entries.associateBy { it.id }
    fun find(id: String): BuiltInPromptSpec? = byId[id]
    fun groupOf(id: String): PromptGroup = byId[id]?.group ?: when (id) {
        "builtin.full_analysis.v1", "builtin.full_analysis.v2" -> PromptGroup.COMMON_ANALYSIS
        else -> PromptGroup.COMMON
    }
    fun isAdvanced(id: String): Boolean = id in byId
}
