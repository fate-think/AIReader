<div align="center">

# AIReader

**一款专注于快速、高效阅读的原生 Android AI 阅读助手。**

长文虽长，重点不藏。

[English](README.md) · **简体中文**

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/fate-think/AIReader/releases)
[![License](https://img.shields.io/badge/license-Apache--2.0-2EA043?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/github/v/release/fate-think/AIReader?style=flat-square&color=2F6FEB)](https://github.com/fate-think/AIReader/releases)
[![Downloads](https://img.shields.io/github/downloads/fate-think/AIReader/total?style=flat-square&color=0E8A8A)](https://github.com/fate-think/AIReader/releases)

</div>

## 简介

AIReader 是一款面向书籍、长文章及其他长文本的 AI 辅助阅读工具。支持导入本地文档和 EPUB 电子书，借助大语言模型逐段提取重要信息、分析全文、整理知识及深入理解文章内容。

AIReader 不绑定特定的大语言模型服务。你既可以配置自己的 API，在应用内直接进行 AI 阅读和对话，也可以将整理好的提示词与文章发送到其他 AI 客户端。

## 功能

- **文档导入** — 支持剪贴板快速导入及本地 TXT、Markdown（MD）、EPUB 文件导入，自动识别文本编码，并支持手动切换 UTF-8、UTF-16、GB18030、GBK 等编码。
- **电子书导入** — 支持 EPUB 2 和 EPUB 3，提供多级章节目录、展开折叠、关键词搜索、批量选择、仅看已选、正文统计及补充正文选择。导入后可随时重选章节，无需重新打开原始文件。
- **文章切分** — 支持按段数或目标长度无损切分长文章，提供切分预览、分段编辑、重新切分及恢复全文。超长文档和电子书可切分后导入，便于分段阅读。
- **AI 阅读** — 内置 70 多种阅读模式，涵盖逐段信息提取、全文分析、知识整理、深度解读等阅读需求，支持自定义提示词。
- **AI 对话** — 支持全新对话、基于本文对话及继续追问，围绕文章内容进行深入交流。
- **文章预处理** — 支持标题编号、段落编号及自定义段落分组，可预览预处理结果与最终发送给模型的完整内容。
- **模型配置** — 支持 OpenAI 兼容的 Chat Completions API、多套模型配置、自定义服务地址、思考深度、流式输出、请求超时及自动重试。
- **无 API 阅读** — 无需配置 API，即可整理提示词和文章，并将最终内容复制到其他 AI 客户端使用。
- **Markdown 工作区** — 支持 Markdown 编辑、预览、全屏阅读、字号调节、HTML 转换及文件导出。
- **浏览器阅读与听书** — 支持在外部浏览器中打开 HTML 阅读报告，并借助 Microsoft Edge 等浏览器的朗读功能听书。
- **阅读历史** — 本地保存阅读报告，可选择保留文章原文及请求内容，方便随时回顾阅读成果。
- **个性化设置** — 支持自定义 TTF 字体、字号调节、多语言、浅色及深色主题。

## 安装

AIReader 支持 Android 8.0（API 26）及以上版本。

前往 [GitHub Releases](https://github.com/fate-think/AIReader/releases) 下载最新正式版 APK 并安装。

Debug 与 Release 使用独立的应用包名，可以在同一设备上并存，应用数据互相隔离。

## 使用方法

### 通过 API 阅读

1. 在「设置」中添加大语言模型 API 配置。
2. 导入本地文档、EPUB 电子书，或直接粘贴文章。
3. 根据需要切分长文章，并选择合适的阅读提示词。
4. 点击「开始阅读」，获取 AI 阅读结果。
5. 查看、编辑、保存阅读报告，或基于本文继续对话。

### 使用其他 AI 客户端

1. 导入文章并选择阅读提示词。
2. 点击「预览最终发送内容」。
3. 复制完整内容至其他 AI 客户端。
4. 将生成的 Markdown 结果粘贴回 AIReader，即可继续阅读、编辑或导出。

### 在浏览器中听书

在 Markdown 工作区选择「更多操作」→「浏览器打开」，使用 Microsoft Edge 等支持朗读功能的浏览器打开阅读报告，即可收听 AI 整理后的内容。

> 朗读功能由外部浏览器提供，并非 AIReader 内置 TTS。

## 隐私

- 阅读历史、应用设置及模型配置保存在本地。
- API Key 通过 Android Keystore 相关机制加密保护。
- 本地文档及 EPUB 的解析、章节选择和文章切分在设备端完成。
- 使用 AI 阅读或对话功能时，相关正文及提示词会发送至你所配置的模型服务。
- AIReader 不提供内置的免费模型额度，模型服务的费用及隐私政策由相应服务商决定。

## 构建

AIReader 使用 Kotlin、Jetpack Compose、Material 3、Room、DataStore 和 OkHttp 构建。

在已配置 Android SDK 和 JDK 的环境中，使用项目自带的 Gradle Wrapper：

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

项目提供 GitHub Actions 手动构建工作流，支持 Debug APK 和已签名的 Release APK 构建。

Release 构建需要配置相应的签名凭据。项目开发及工程规范请参阅 [AGENTS.md](AGENTS.md)。

## 反馈

欢迎通过 [GitHub Issues](https://github.com/fate-think/AIReader/issues) 反馈问题或提出建议。

请勿在公开反馈中附带 API Key、私人文章、电子书正文及其他敏感信息。

## Star History

<div align="center">
  <a href="https://star-history.com/#fate-think/AIReader&Date">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=fate-think/AIReader&type=Date&theme=dark" />
      <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=fate-think/AIReader&type=Date" />
      <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=fate-think/AIReader&type=Date" />
    </picture>
  </a>
</div>

## 开源协议

[Apache License 2.0](LICENSE)

## 感谢

- [Linux.do](https://linux.do)
