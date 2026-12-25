<div align="center">

# AIReader

**A native Android AI reading assistant designed for fast and efficient reading.**

Long texts, clear insights.

**English** · [简体中文](README_zh.md)

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/fate-think/AIReader/releases)
[![License](https://img.shields.io/badge/license-Apache--2.0-2EA043?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/github/v/release/fate-think/AIReader?style=flat-square&color=2F6FEB)](https://github.com/fate-think/AIReader/releases)
[![Downloads](https://img.shields.io/github/downloads/fate-think/AIReader/total?style=flat-square&color=0E8A8A)](https://github.com/fate-think/AIReader/releases)

</div>

## Overview

AIReader is an AI-powered reading assistant for books, long articles, and other long-form content. It supports importing local documents and EPUB eBooks, using large language models to extract key information paragraph by paragraph, analyze entire texts, organize knowledge, and deepen your understanding.

AIReader is not tied to any specific AI model provider. You can configure your own API for AI-assisted reading and conversations directly within the app, or use prepared prompts and articles with other AI clients.

## Features

- **Document Import** — Quickly import text from the clipboard or local TXT, Markdown (MD), and EPUB files. Supports automatic text encoding detection and manual encoding selection, including UTF-8, UTF-16, GB18030, and GBK.
- **eBook Import** — Supports EPUB 2 and EPUB 3 with hierarchical tables of contents, expandable chapters, keyword search, bulk selection, selected-only filtering, text statistics, and supplemental content selection. Reselect chapters after importing without reopening the original file.
- **Article Splitting** — Split long articles without losing content, by section count or target text length. Supports split previews, individual section editing, re-splitting, and restoring the full text. Long documents and eBooks can be split into manageable sections during import.
- **AI Reading** — Over 70 built-in reading modes covering paragraph-by-paragraph information extraction, full-text analysis, knowledge organization, in-depth interpretation, and more. Supports custom prompts.
- **AI Chat** — Start new conversations, chat about the current article, and ask follow-up questions to explore its content in greater depth.
- **Article Preprocessing** — Supports heading numbering, paragraph numbering, and customizable paragraph grouping. Preview both the preprocessed article and the complete content to be sent to the model.
- **Model Configuration** — Supports OpenAI-compatible Chat Completions APIs, multiple API configurations, custom service endpoints, reasoning effort settings, streaming responses, request timeouts, and automatic retries.
- **Reading Without an API** — Prepare prompts and articles without configuring an API, then copy the final content into other AI clients.
- **Markdown Workspace** — Supports Markdown editing, rendered previews, full-screen reading, adjustable font sizes, HTML conversion, and file export.
- **Browser Reading & Listening** — Open HTML reading reports in external browsers and listen to them using read-aloud features in browsers such as Microsoft Edge.
- **Reading History** — Save reading reports locally, with the option to retain original articles and model request content for future reference.
- **Personalization** — Supports custom TTF fonts, adjustable font sizes, multiple languages, and light and dark themes.

## Installation

AIReader supports Android 8.0 (API 26) and later.

Download and install the latest release APK from [GitHub Releases](https://github.com/fate-think/AIReader/releases).

Debug and Release builds use separate application IDs, allowing both versions to coexist on the same device with isolated app data.

## Getting Started

### Reading with an API

1. Add an AI model API configuration in Settings.
2. Import a local document or EPUB eBook, or paste an article directly.
3. Split long articles as needed and select a suitable reading prompt.
4. Tap **Start Reading** to generate AI reading results.
5. View, edit, and save the reading report, or continue the conversation based on the article.

### Using Other AI Clients

1. Import an article and select a reading prompt.
2. Tap **Preview Final Request**.
3. Copy the complete content into another AI client.
4. Paste the generated Markdown results back into AIReader for reading, editing, or exporting.

### Listening in a Browser

In the Markdown workspace, select **More Actions → Open in Browser**. Open the reading report in Microsoft Edge or another browser with a read-aloud feature to listen to AI-generated reading content.

> Text-to-speech is provided by the external browser, not by a built-in TTS engine in AIReader.

## Privacy

- Reading history, app settings, and model configurations are stored locally.
- API keys are encrypted using Android Keystore-backed mechanisms.
- Local document and EPUB parsing, chapter selection, and article splitting are performed on the device.
- When using AI reading or chat features, relevant article content and prompts are sent to your configured AI model service.
- AIReader does not include free AI model credits. Service costs and privacy policies depend on your chosen provider.

## Build

AIReader is built with Kotlin, Jetpack Compose, Material 3, Room, DataStore, and OkHttp.

With the Android SDK and JDK properly configured, use the project's Gradle Wrapper:

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

The project provides manually triggered GitHub Actions workflows for building Debug APKs and signed Release APKs.

Release builds require the appropriate signing credentials. For project development guidelines and engineering conventions, see [AGENTS.md](AGENTS.md).

## Feedback

Bug reports and suggestions are welcome through [GitHub Issues](https://github.com/fate-think/AIReader/issues).

Please do not include API keys, private articles, eBook content, or other sensitive information in public feedback.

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

## License

[Apache License 2.0](LICENSE)

## Acknowledgments

- [Linux.do](https://linux.do)
