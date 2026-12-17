package me.aireader.app

import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class OpenAiCompatibleClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenAiCompatibleClient
    private val key = "test-secret-key"

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenAiCompatibleClient(allowHttpForTests = true)
    }

    @After fun tearDown() { server.shutdown() }

    private fun config(streaming: Boolean = false) = ApiConfig(
        baseUrl = server.url("/proxy/custom/v1").toString(), modelId = "test-model", streaming = streaming,
        network = NetworkStabilitySettings(autoRetry = false))

    private fun response(text: String) = """{"choices":[{"message":{"content":"$text"}}]}"""
    private fun sse(text: String) = """data: {"choices":[{"delta":{"content":"$text"},"finish_reason":null}]}""" + "\n\n"

    @Test fun baseUrlPreservesCustomPathAndAppendsEndpoint() {
        assertEquals("/proxy/custom/v1/chat/completions", client.endpoint(config().baseUrl).encodedPath)
        assertEquals("/proxy/custom/v1/chat/completions",
            client.endpoint(server.url("/proxy/custom/v1/").toString()).encodedPath)
    }

    @Test fun completeEndpointIsNotAppendedTwice() {
        assertEquals("/proxy/v1/chat/completions",
            client.endpoint(server.url("/proxy/v1/chat/completions").toString()).encodedPath)
        assertEquals("/proxy/v1/chat/completions",
            client.endpoint(server.url("/proxy/v1/chat/completions/").toString()).encodedPath)
    }

    @Test fun v1IsNotRepeated() {
        val path = client.endpoint(server.url("/v1/").toString()).encodedPath
        assertEquals("/v1/chat/completions", path)
    }

    @Test fun modelsEndpointUsesBasePathOrCompleteChatUrl() {
        assertEquals("/proxy/custom/v1/models", client.modelsEndpoint(config().baseUrl).encodedPath)
        assertEquals("/proxy/v1/models", client.modelsEndpoint(
            server.url("/proxy/v1/chat/completions").toString()).encodedPath)
    }

    @Test fun modelListUsesCurrentKeyAndFiltersInvalidOrRepeatedIds() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"model-a"},{"id":"model-a"},
            {"id":"  "},{"id":"model-b"},{}]}"""))
        assertEquals(listOf("model-a", "model-b"), client.listModels(config(), key))
        val request = server.takeRequest()
        assertEquals("/proxy/custom/v1/models", request.path)
        assertEquals("Bearer $key", request.getHeader("Authorization"))
    }

    @Test fun modelListCanOmitKeyAndReportsUnsupportedEndpoint() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val error = runCatching { client.listModels(config(), null) }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("不支持模型列表"))
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun modelListHandlesEmptyInvalidAndDeniedResponses() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        assertTrue(client.listModels(config(), key).isEmpty())
        server.enqueue(MockResponse().setBody("not-json"))
        assertTrue(ApiErrorMapper.message(runCatching { client.listModels(config(), key) }
            .exceptionOrNull()!!).contains("无法解析模型列表"))
        for (code in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("private response"))
            val error = runCatching { client.listModels(config(), key) }.exceptionOrNull()!!
            assertFalse(ApiErrorMapper.message(error).contains("private response"))
        }
    }

    @Test fun thinkingAndBodyAreSeparateAndEmptyDeltasDoNotAdvance() = runBlocking {
        val body = """data: {"choices":[{"delta":{"role":"assistant","reasoning_content":"需要","content":null}}]}""" + "\n\n" +
            """data: {"choices":[{"delta":{"reasoning_content":"分析","content":"正文"}}]}""" + "\n\n" +
            """data: {"choices":[{"delta":{"reasoning_content":null,"content":"内容"}}]}""" + "\n\n" +
            """data: {"choices":[{"delta":{"reasoning_content":"","content":""}}]}""" + "\n\n" +
            "data: [DONE]\n\n"
        server.enqueue(MockResponse().setChunkedBody(body, 1))
        val events = client.complete(config(streaming = true), key, "文章").toList()
        assertEquals(ReadingEvent.Connected, events.first())
        assertEquals("需要分析", events.filterIsInstance<ReadingEvent.Thinking>().joinToString("") { it.value })
        assertEquals("正文内容", events.filterIsInstance<ReadingEvent.Text>().joinToString("") { it.value })
        assertEquals(ReadingEvent.Finished, events.last())
    }

    @Test fun ordinaryAndSegmentedReadingSendExactlyThePreviewAndKeepTheReportOrigin() = runBlocking {
        val mode = ReadingMode("mode", "阅读模式", "完整提示词", false)
        val original = ArticleDocument.plain("第一段。\r\n第二段。\r\n第三段。\r\n")
        val first = original.withSplit(ArticleSplitter.split(original.current, SplitMode.COUNT, 3))
        val second = first.select(1)
        assertNotEquals(first.workItemId, second.workItemId)
        assertEquals(0, server.requestCount)
        for (document in listOf(original, first, second)) {
            val snapshot = ReaderState(document = document, modes = listOf(mode), selectedModeId = mode.id)
            val preview = requireNotNull(snapshot.buildReadingPreview())
            val sent = ArticlePreprocessor.process(document.current, snapshot.preprocessOptions)
            assertEquals(sent, preview.processedArticle)
            assertEquals(buildUserMessage(mode.prompt, sent), preview.userMessage)

            server.enqueue(MockResponse().setBody(response("阅读报告")))
            client.complete(config(), key, preview.userMessage).toList()
            val body = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            assertEquals(1, body.length())
            assertEquals("user", body.getJSONObject(0).getString("role"))
            assertEquals(preview.userMessage, body.getJSONObject(0).getString("content"))

            val capture = HistoryCapture.start(snapshot.article, mode, "model", "profile",
                HistorySaveOptions(), preview.userMessage)
            val origin = preview.followupOrigin(capture.requestId, snapshot.document)
            val report = snapshot.withMarkdownGenerationStarted().withGeneratedMarkdown("报告", ReadingStatus.Completed)
            val newParts = first.withSplit(ArticleSplitter.split(first.fullText(), SplitMode.COUNT, 3))
            val switched = report.changeDocument(document, newParts)
            assertEquals(document.source, switched.reportPart)
            assertNotEquals(newParts.session, switched.reportPart?.session)
            assertEquals("报告", switched.result)
            assertEquals(document.workItemId, origin.workItemId)
            assertEquals(sent, origin.articleSent)
            assertEquals(mode.prompt, origin.prompt)
            val record = requireNotNull(capture.onEvent(ReadingEvent.Finished, switched.result))
            assertEquals(document.current, record.originalArticle)
            assertEquals(preview.userMessage, record.finalUserMessage)
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun importedMarkdownUsesTheExistingRequestAndNeverSendsSourceMetadata() = runBlocking {
        val mode = ReadingMode("mode", "阅读", "提示词", false)
        val markdown = "# 标题\r\n\r\n- **保留** [链接](relative.md)\r\n\r\n第二部分。"
        val source = DocumentSource("private-file.md", DocumentFormat.MARKDOWN, "content://test/private", "text/markdown", 84)
        val raw = DocumentDecoder.decode(TextDocumentReader.read(markdown.byteInputStream(), null)).text
        val full = ArticleDocument.plain(raw, source)
        val split = full.withSplit(ArticleSplitter.split(raw, SplitMode.COUNT, 2)).select(1)
        assertEquals(0, server.requestCount)
        for (document in listOf(full, split)) {
            val reader = ReaderState(document = document, modes = listOf(mode), selectedModeId = mode.id,
                preprocessOptions = PreprocessOptions(enabled = false))
            val rawPreview = requireNotNull(reader.buildReadingPreview())
            assertEquals(document.current, rawPreview.processedArticle)
            val enabled = PreprocessOptions(enabled = true)
            assertEquals(ArticlePreprocessor.process(document.current, enabled),
                reader.copy(preprocessOptions = enabled).buildReadingPreview()?.processedArticle)
            server.enqueue(MockResponse().setBody(response("已读")))
            client.complete(config(), key, rawPreview.userMessage).toList()
            val content = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
                .getJSONObject(0).getString("content")
            assertEquals(buildUserMessage(mode.prompt, document.current), content)
            assertFalse(content.contains(source.uri))
            assertFalse(content.contains(source.displayName!!))
        }
    }

    @Test fun onlyOneUserMessageContainsCompletePromptAndProcessedArticle() {
        val processed = ArticlePreprocessor.process("甲。\n乙。", PreprocessOptions(paraOnce = 3))
        val message = buildUserMessage("完整提示词\n", processed)
        val request = client.buildRequest(config(), key, message)
        val buffer = okio.Buffer()
        request.body!!.writeTo(buffer)
        val body = JSONObject(buffer.readUtf8())
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals("完整提示词\n{段落1} 甲。乙。", messages.getJSONObject(0).getString("content"))
        assertEquals(message, messages.getJSONObject(0).getString("content"))
    }

    @Test fun chatRequestPreservesRolesAndUsesExistingGlobalParameters() {
        val request = client.buildMessagesRequest(config().copy(maxOutputTokens = 4096,
            reasoning = ReasoningSettings(true, ReasoningEffort.HIGH)), key,
            listOf(ApiChatMessage("user", "fixed context"), ApiChatMessage("user", "Q1"),
                ApiChatMessage("assistant", "A1"), ApiChatMessage("user", "Q2")))
        val buffer = okio.Buffer()
        request.body!!.writeTo(buffer)
        val body = JSONObject(buffer.readUtf8())
        val messages = body.getJSONArray("messages")
        assertEquals(4, messages.length())
        assertEquals("assistant", messages.getJSONObject(2).getString("role"))
        assertEquals("Q2", messages.getJSONObject(3).getString("content"))
        assertEquals(4096, body.getInt("max_tokens"))
        assertEquals("high", body.getString("reasoning_effort"))
        assertFalse(body.has("max_completion_tokens"))
    }

    @Test fun temperatureCanBeOmittedAndMaxTokensIsCorrect() {
        val request = client.buildRequest(config().copy(sendTemperature = false, maxOutputTokens = 8192), key, "正文")
        val buffer = okio.Buffer()
        request.body!!.writeTo(buffer)
        val json = JSONObject(buffer.readUtf8())
        assertFalse(json.has("temperature"))
        assertEquals(8192, json.getInt("max_tokens"))
        assertFalse(json.has("max_completion_tokens"))
    }

    @Test fun maxTokensCanBeOmittedWithoutReplacement() {
        val request = client.buildRequest(config().copy(sendMaxTokens = false), key, "正文")
        val buffer = okio.Buffer()
        request.body!!.writeTo(buffer)
        val json = JSONObject(buffer.readUtf8())
        assertFalse(json.has("max_completion_tokens"))
        assertFalse(json.has("max_tokens"))
    }

    @Test fun nonStreamingResponseIsParsed() = runBlocking {
        server.enqueue(MockResponse().setBody(response("阅读报告")))
        val text = client.complete(config(), key, "正文").filterIsInstance<ReadingEvent.Text>()
            .map { it.value }.toList().joinToString("")
        assertEquals("阅读报告", text)
    }

    @Test fun streamingTextIsAppendedInOrderWithMultipleEvents() = runBlocking {
        val body = sse("你好") + sse("，世界") + "data: [DONE]\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        val events = client.complete(config(streaming = true), key, "正文").toList()
        assertEquals("你好，世界", events.filterIsInstance<ReadingEvent.Text>().joinToString("") { it.value })
        assertEquals(ReadingEvent.Finished, events.last())
    }

    @Test fun longStreamingResponsePreservesEveryChunkExactlyOnce() = runBlocking {
        val pieces = (1..120).map { "第${it}段。" }
        val body = pieces.joinToString("") { sse(it) } + "data: [DONE]\n\n"
        server.enqueue(MockResponse().setBody(body))
        val actual = client.complete(config(streaming = true), key, "正文")
            .filterIsInstance<ReadingEvent.Text>().toList().joinToString("") { it.value }
        assertEquals(pieces.joinToString(""), actual)
    }

    @Test fun sseWorksAcrossNetworkChunkBoundaries() = runBlocking {
        val body = sse("中文") + "data: [DONE]\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setChunkedBody(body, 1))
        val text = client.complete(config(streaming = true), key, "正文")
            .filterIsInstance<ReadingEvent.Text>().map { it.value }.toList().joinToString("")
        assertEquals("中文", text)
    }

    @Test fun sseAcceptsCrLfAndIgnoresEmptyDelta() = runBlocking {
        val body = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":null}]}\r\n\r\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"中文\"},\"finish_reason\":null}]}\r\n\r\n" +
            "data: [DONE]\r\n\r\n"
        server.enqueue(MockResponse().setBody(body))
        val text = client.complete(config(true), key, "正文").toList()
            .filterIsInstance<ReadingEvent.Text>().joinToString("") { it.value }
        assertEquals("中文", text)
    }

    @Test fun doneEndsStreamNormally() = runBlocking {
        server.enqueue(MockResponse().setBody(sse("完成") + "data: [DONE]\n\n"))
        assertEquals(ReadingEvent.Finished, client.complete(config(true), key, "正文").toList().last())
    }

    @Test fun finishReasonCanEndStreamWithoutDone() = runBlocking {
        server.enqueue(MockResponse().setBody(sse("完成") +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"))
        assertEquals(ReadingEvent.Finished, client.complete(config(true), key, "正文").toList().last())
    }

    @Test fun missingDoneAndFinishReasonIsAnError() = runBlocking {
        server.enqueue(MockResponse().setBody(sse("部分内容")))
        val error = runCatching { client.complete(config(true), key, "正文").toList() }.exceptionOrNull()
        assertTrue(error is ApiException)
        assertTrue(ApiErrorMapper.message(error!!).contains("连接中断"))
    }

    @Test fun cancellationStopsReadingAndCancelsCall() = runBlocking {
        server.enqueue(MockResponse().setBody(sse("第一段") + sse("第二段") + "data: [DONE]\n\n"))
        var call: okhttp3.Call? = null
        val first = client.complete(config(true), key, "正文", onCallCreated = { call = it }).take(1).toList()
        assertEquals(1, first.size)
        withTimeout(2_000) { while (call?.isCanceled() != true) delay(10) }
        assertTrue(call?.isCanceled() == true)
    }

    @Test fun oldRequestGenerationCannotUpdateNewRequest() {
        val generation = RequestGeneration()
        val old = generation.next()
        generation.invalidate()
        val current = generation.next()
        assertFalse(generation.isCurrent(old))
        assertTrue(generation.isCurrent(current))
    }

    @Test fun http401MapsToKeyHintWithoutExposingBody() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("secret response body"))
        val error = runCatching { client.complete(config(), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("API Key"))
        assertFalse(ApiErrorMapper.message(error!!).contains("secret response body"))
    }

    @Test fun http429MentionsPossibleRateOrQuotaLimit() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        val error = runCatching { client.complete(config(), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("可能"))
    }

    @Test fun http500GetsFriendlyMessage() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        val error = runCatching { client.complete(config(), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("500"))
    }

    @Test fun invalidJsonIsReported() = runBlocking {
        server.enqueue(MockResponse().setBody("not json"))
        val error = runCatching { client.complete(config(), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("JSON"))
    }

    @Test fun malformedSseAndServerErrorEventsAreReported() = runBlocking {
        server.enqueue(MockResponse().setBody("data: {bad json}\n\n"))
        val malformed = runCatching { client.complete(config(true), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(malformed!!).contains("流式响应格式"))

        server.enqueue(MockResponse().setBody("event: error\ndata: {\"error\":\"rejected\"}\n\n"))
        val rejected = runCatching { client.complete(config(true), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(rejected!!).contains("服务端"))
    }

    @Test fun emptyResponseIsReported() = runBlocking {
        server.enqueue(MockResponse().setBody(response("")))
        val error = runCatching { client.complete(config(), key, "正文").toList() }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("空内容"))
    }

    @Test fun knownHttpErrorsGetSpecificHints() {
        assertTrue(ApiErrorMapper.httpStatus(400).contains("参数"))
        assertTrue(ApiErrorMapper.httpStatus(403).contains("权限"))
        assertTrue(ApiErrorMapper.httpStatus(404).contains("地址"))
        assertTrue(ApiErrorMapper.httpStatus(408).contains("超时"))
        assertTrue(ApiErrorMapper.httpStatus(502).contains("暂时不可用"))
    }

    @Test fun connectionTestUsesIndependentShortMessageAndSelectedRequestSettings() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(sse("OK") + "data: [DONE]\n\n"))
        client.testConnection(config(streaming = true).copy(sendTemperature = false,
            maxOutputTokens = 4096), key)
        val recorded = server.takeRequest()
        val json = JSONObject(recorded.body.readUtf8())
        assertEquals("请只回复 OK。", json.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertEquals("test-model", json.getString("model"))
        assertEquals("Bearer $key", recorded.getHeader("Authorization"))
        assertTrue(json.getBoolean("stream"))
        assertEquals(4096, json.getInt("max_tokens"))
        assertFalse(json.has("temperature"))
    }

    @Test fun connectionTestAlsoSupportsNonStreamingAndOmittedTokenField() = runBlocking {
        server.enqueue(MockResponse().setBody(response("OK")))
        client.testConnection(config().copy(sendMaxTokens = false,
            maxOutputTokens = 128), key)
        val json = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(json.getBoolean("stream"))
        assertFalse(json.has("max_completion_tokens"))
        assertFalse(json.has("max_tokens"))
        assertEquals(1.0, json.getDouble("temperature"), 0.0)
    }

    @Test fun pastedKeyWithSurroundingWhitespaceWorksBeforeSaving() = runBlocking {
        server.enqueue(MockResponse().setBody(response("OK")))
        client.testConnection(config(), "  $key\r\n")
        assertEquals("Bearer $key", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun embeddedNewlineInKeyIsRejectedWithoutLeakingIt() {
        val invalidKey = "first\nsecond"
        val error = runCatching { client.buildRequest(config(), invalidKey, "正文") }.exceptionOrNull()
        assertTrue(error is ApiException)
        val message = ApiErrorMapper.message(error!!)
        assertTrue(message.contains("换行"))
        assertFalse(message.contains(invalidKey))
    }

    @Test fun keyIsOnlyInAuthorizationHeaderAndNeverInErrorText() {
        val request = client.buildRequest(config(), key, "正文")
        val buffer = okio.Buffer()
        request.body!!.writeTo(buffer)
        assertFalse(buffer.readUtf8().contains(key))
        assertEquals("Bearer $key", request.header("Authorization"))
        assertFalse(ApiErrorMapper.message(IllegalStateException(key)).contains(key))
    }

    @Test fun redirectsDoNotSendAuthorizationToAnotherHost() = runBlocking {
        val other = MockWebServer()
        other.start()
        try {
            server.enqueue(MockResponse().setResponseCode(302)
                .setHeader("Location", other.url("/stolen")))
            val error = runCatching { client.complete(config(), key, "正文").toList() }.exceptionOrNull()
            assertTrue(ApiErrorMapper.message(error!!).contains("重定向"))
            assertNull(other.takeRequest(200, TimeUnit.MILLISECONDS))
        } finally { other.shutdown() }
    }

    @Test fun httpIsRejectedByDefault() {
        val production = OpenAiCompatibleClient()
        val error = runCatching { production.endpoint(server.url("/v1").toString()) }.exceptionOrNull()
        assertTrue(ApiErrorMapper.message(error!!).contains("HTTPS"))
    }

    @Test fun httpRequiresOptInAndHttpsWorksRegardlessOfSetting() {
        val production = OpenAiCompatibleClient()
        val httpUrl = server.url("/v1").toString()
        val rejected = runCatching {
            production.buildRequest(config().copy(allowHttp = false), key, "正文")
        }.exceptionOrNull()
        assertTrue(rejected is ApiException)
        assertEquals("http", production.buildRequest(config().copy(allowHttp = true), key, "正文").url.scheme)
        assertEquals("/v1/chat/completions", production.endpoint(httpUrl, allowHttp = true).encodedPath)

        val https = ApiConfig(baseUrl = "https://example.com/v1", modelId = "test-model")
        assertEquals("https", production.buildRequest(https, key, "正文").url.scheme)
        assertEquals("https", production.buildRequest(https.copy(allowHttp = true), key, "正文").url.scheme)
    }

    @Test fun optedInHttpWorksForConnectionTest() = runBlocking {
        server.enqueue(MockResponse().setBody(response("OK")))
        val production = OpenAiCompatibleClient()
        production.testConnection(config().copy(allowHttp = true), key)
        assertEquals("/proxy/custom/v1/chat/completions", server.takeRequest().path)
    }
}
