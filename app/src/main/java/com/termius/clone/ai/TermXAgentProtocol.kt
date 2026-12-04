package com.termius.clone.ai

import android.util.Log
import com.termius.clone.data.model.AiAgentConfig
import com.termius.clone.data.model.AiChatMessage
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * TermX Agent 协议解析、思考链兼容整形与文本工具抽取层。
 * 从 TermXAgentClient 拆出以保持执行循环与协议细节解耦。
 */
object TermXAgentProtocol {
    private const val TAG = "TermXAgentClient"

    val VALID_TOOL_NAMES = setOf(
        "list_saved_hosts",
        "select_target_host",
        "detect_host_environment",
        "execute_shell_command",
        "read_active_terminal_screen",
        "web_search"
    )

    private val generatedToolIdCounter = AtomicLong(0L)

    data class ExecutedToolRecord(
        val step: Int,
        val toolName: String,
        val commandOrArgs: String,
        val observation: String
    )

    private val reasoningPassthroughModels: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet<String>())

    fun markReasoningModel(modelName: String) {
        val trimmed = modelName.trim()
        if (trimmed.isNotEmpty()) reasoningPassthroughModels.add(trimmed)
    }

    fun unmarkReasoningModel(modelName: String) {
        reasoningPassthroughModels.remove(modelName.trim())
    }

    fun resolveToolName(funcObj: JSONObject?, toolObj: JSONObject?, id: String = ""): String {
        val name = when {
            funcObj != null && !funcObj.isNull("name") -> funcObj.optString("name", "").trim()
            toolObj != null && !toolObj.isNull("name") -> toolObj.optString("name", "").trim()
            else -> ""
        }
        if (name.isNotEmpty() && name != "null") return name

        val cleanId = id.trim()
        if (cleanId.isNotEmpty() && cleanId != "null") {
            for (validTool in VALID_TOOL_NAMES) {
                if (cleanId.startsWith(validTool, ignoreCase = true) || cleanId.contains(validTool, ignoreCase = true)) {
                    return validTool
                }
            }
            val match = Regex("^([a-zA-Z0-9_]+)[-_]").find(cleanId)
            if (match != null) {
                val candidate = match.groupValues[1]
                if (candidate.isNotBlank() && candidate != "call") return candidate
            }
        }
        return ""
    }

    fun extractToolArgumentsString(funcObj: JSONObject?, toolObj: JSONObject?): String {
        val raw = funcObj?.opt("arguments")
            ?: toolObj?.opt("arguments")
            ?: funcObj?.opt("args")
            ?: toolObj?.opt("args")
            ?: funcObj?.opt("parameters")
            ?: toolObj?.opt("parameters")
            ?: funcObj?.opt("input")
            ?: toolObj?.opt("input")
            ?: funcObj?.opt("params")
            ?: toolObj?.opt("params")
            ?: return ""

        return when (raw) {
            is JSONObject -> raw.toString()
            is JSONArray -> raw.toString()
            is String -> {
                val trimmed = raw.trim()
                if (trimmed == "null") "" else raw
            }
            else -> raw.toString()
        }
    }

    fun flushToolCallsFromMap(
        toolCallMap: Map<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>,
        toolCallsDetected: MutableList<JSONObject>
    ) {
        for ((idx, triple) in toolCallMap) {
            val id = triple.first.toString().trim()
            var name = triple.second.toString().trim()
            val args = triple.third.toString().trim()

            if (name.isEmpty() && id.isNotEmpty()) {
                name = resolveToolName(null, null, id)
            }

            if (name.isNotEmpty()) {
                val finalId = if (id.isNotEmpty() && id != "null") {
                    id
                } else {
                    "call_gen_${System.currentTimeMillis()}_${idx}"
                }
                val exists = toolCallsDetected.any { it.optString("id") == finalId }
                if (!exists) {
                    toolCallsDetected.add(
                        JSONObject().apply {
                            put("id", finalId)
                            put("type", "function")
                            put(
                                "function",
                                JSONObject().apply {
                                    put("name", name)
                                    put("arguments", if (args.isNotBlank()) args else "{}")
                                }
                            )
                        }
                    )
                }
            }
        }
    }

    fun sanitizeMessagesForTextMode(source: JSONArray, isFinalStep: Boolean = false): JSONArray {
        val clean = JSONArray()
        for (i in 0 until source.length()) {
            val msg = source.getJSONObject(i)
            val role = msg.optString("role", "")
            when (role) {
                "tool" -> {
                    val toolName = msg.optString("name", "tool")
                    val content = msg.optString("content", "")
                    clean.put(JSONObject().apply {
                        put("role", "user")
                        put("content", "【工具执行观测结果 (Tool Observation for $toolName)】:\n$content")
                    })
                }
                "assistant" -> {
                    val rawContent = msg.optString("content", "")
                    val toolCalls = msg.optJSONArray("tool_calls")
                    if (toolCalls != null && toolCalls.length() > 0) {
                        val sb = StringBuilder()
                        if (rawContent.isNotBlank() && rawContent != "null") {
                            sb.append(rawContent).append("\n\n")
                        }
                        sb.append("【执行操作计划】:")
                        for (j in 0 until toolCalls.length()) {
                            val tc = toolCalls.getJSONObject(j)
                            val fn = tc.optJSONObject("function")?.optString("name") ?: ""
                            val args = tc.optJSONObject("function")?.optString("arguments") ?: ""
                            sb.append("\n- 调用工具 `$fn` 参数: $args")
                        }
                        clean.put(JSONObject().apply {
                            put("role", "assistant")
                            put("content", sb.toString().trim())
                            if (msg.has("reasoning_content")) {
                                put("reasoning_content", msg.optString("reasoning_content", ""))
                            }
                        })
                    } else {
                        clean.put(JSONObject().apply {
                            put("role", "assistant")
                            put("content", if (rawContent.isNotBlank() && rawContent != "null") rawContent else "已规划下一步操作。")
                            if (msg.has("reasoning_content")) {
                                put("reasoning_content", msg.optString("reasoning_content", ""))
                            }
                        })
                    }
                }
                else -> clean.put(msg)
            }
        }
        if (isFinalStep) {
            clean.put(JSONObject().apply {
                put("role", "user")
                put("content", "【系统指令】: 自动化运维工具执行阶段已完成。请基于上述所有工具返回的真实观测结果与命令输出，向用户输出完整的 Markdown 格式运维总结报告与排障结论。无需再调用任何工具。")
            })
        }
        return ContextCompactor.mergeConsecutiveSameRoleMessages(clean)
    }

    fun needsReasoningPassthrough(config: AiAgentConfig, history: List<AiChatMessage>): Boolean {
        val name = config.modelName.lowercase()
        if (name.contains("thinking") || name.contains("reasoner") || name.contains("reasoning")) return true
        if (reasoningPassthroughModels.contains(config.modelName.trim())) return true
        return history.any { it.role == "assistant" && it.safeReasoning.isNotBlank() }
    }

    fun isReasoningPassthroughRequired(errorBody: String): Boolean {
        val lower = errorBody.lowercase()
        return lower.contains("reasoning_content") || lower.contains("reasoning content")
    }

    fun isReasoningPassthroughRejected(errorBody: String): Boolean {
        if (!isReasoningPassthroughRequired(errorBody)) return false
        val lower = errorBody.lowercase()
        if (lower.contains("must be passed back") || lower.contains("passed back to the api")) return false
        return lower.contains("not support") || lower.contains("unsupport") ||
            lower.contains("unrecognized") || lower.contains("unknown") ||
            lower.contains("invalid") || lower.contains("extra")
    }

    fun applyReasoningPassthrough(source: JSONArray, passReasoning: Boolean): JSONArray {
        val out = JSONArray()
        for (i in 0 until source.length()) {
            val msg = source.optJSONObject(i) ?: continue
            val copy = JSONObject(msg.toString())
            if (copy.optString("role", "") == "assistant") {
                if (passReasoning) {
                    val existing = copy.optString("reasoning_content", "")
                    copy.put(
                        "reasoning_content",
                        if (existing.isBlank() || existing == "null") "" else existing
                    )
                } else {
                    copy.remove("reasoning_content")
                }
            }
            out.put(copy)
        }
        return out
    }

    fun buildExecutedToolsReport(records: List<ExecutedToolRecord>, hostLabel: String): String {
        val sb = StringBuilder()
        sb.append("### 🚀 自动化运维执行与排障报告\n\n")
        sb.append("智能体已针对【$hostLabel】完成现场运维操作，以下为各步骤执行记录与命令观测输出：\n\n")
        sb.append("| 步骤 | 调用的运维工具 | 目标指令 / 参数 | 执行状态 |\n")
        sb.append("|:---|:---|:---|:---|\n")
        for (r in records) {
            val cleanArgs = r.commandOrArgs.replace("\n", " ").take(60)
            val statusTag = if (r.observation.startsWith("SSH 连接失败") || r.observation.startsWith("命令不能为空") || r.observation.contains("error", ignoreCase = true)) "⚠️ 需关注" else "✅ 成功"
            sb.append("| 第 ${r.step} 步 | `${r.toolName}` | `$cleanArgs` | $statusTag |\n")
        }
        sb.append("\n#### 📋 第一现场执行与观测详情\n\n")
        for (r in records) {
            sb.append("**第 ${r.step} 步 [${r.toolName}]**\n")
            sb.append("```shell\n")
            sb.append("# 执行指令 / 参数:\n")
            sb.append(r.commandOrArgs.trim()).append("\n\n")
            sb.append("# 真实输出与观测:\n")
            sb.append(r.observation.trim()).append("\n")
            sb.append("```\n\n")
        }
        sb.append("💡 **运维建议**：如需进一步针对上述服务或进程执行后续操作，您可以直接回复“继续”或下达具体指令。")
        return sb.toString().trim()
    }

    internal fun parseSseChunk(
        payload: String,
        currentStepReasoning: StringBuilder,
        currentStepContent: StringBuilder,
        fullAccumulatedReasoning: StringBuilder,
        fullAccumulatedContent: StringBuilder,
        toolCallMap: MutableMap<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>,
        toolCallsDetected: MutableList<JSONObject>,
        onChunk: (delta: String, isThinking: Boolean) -> Unit
    ) {
        try {
            val json = JSONObject(payload)
            if (json.has("error")) {
                val errObj = json.optJSONObject("error")
                val errMsg = errObj?.optString("message", "") ?: json.optString("error", "流式通信错误")
                Log.w(TAG, "SSE chunk 包含业务错误: $errMsg")
                return
            }

            val choices = json.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val choice = choices.getJSONObject(0)
                val delta = choice.optJSONObject("delta")
                val message = choice.optJSONObject("message")

                val reasoningDelta = when {
                    delta != null -> extractContentText(delta, "reasoning_content")
                        .ifEmpty { extractContentText(delta, "reasoning") }
                        .ifEmpty { extractContentText(delta, "thought") }
                    message != null -> extractContentText(message, "reasoning_content")
                        .ifEmpty { extractContentText(message, "reasoning") }
                        .ifEmpty { extractContentText(message, "thought") }
                    else -> extractContentText(choice, "reasoning_content")
                        .ifEmpty { extractContentText(choice, "reasoning") }
                }

                if (reasoningDelta.isNotEmpty() && reasoningDelta != "null") {
                    currentStepReasoning.append(reasoningDelta)
                    fullAccumulatedReasoning.append(reasoningDelta)
                    onChunk(reasoningDelta, true)
                }

                val contentDelta = when {
                    delta != null -> extractContentText(delta, "content")
                        .ifEmpty { extractContentText(delta, "text") }
                    message != null -> extractContentText(message, "content")
                        .ifEmpty { extractContentText(message, "text") }
                    else -> extractContentText(choice, "text")
                        .ifEmpty { extractContentText(choice, "content") }
                }

                if (contentDelta.isNotEmpty() && contentDelta != "null") {
                    onChunk(contentDelta, false)
                    currentStepContent.append(contentDelta)
                    fullAccumulatedContent.append(contentDelta)
                }

                val toolsArr = delta?.optJSONArray("tool_calls")
                    ?: message?.optJSONArray("tool_calls")
                    ?: choice.optJSONArray("tool_calls")

                if (toolsArr != null) {
                    for (i in 0 until toolsArr.length()) {
                        val t = toolsArr.getJSONObject(i)
                        val idx = if (t.has("index")) t.optInt("index", i) else i
                        val id = if (!t.isNull("id")) t.optString("id", "").trim() else ""
                        val func = t.optJSONObject("function") ?: t.optJSONObject("function_call")
                        val name = resolveToolName(func, t, id)
                        val argsPart = extractToolArgumentsString(func, t)

                        val triple = toolCallMap.getOrPut(idx) {
                            Triple(StringBuilder(), StringBuilder(), StringBuilder())
                        }
                        if (id.isNotEmpty() && id != "null" && triple.first.isEmpty()) triple.first.append(id)
                        if (name.isNotEmpty() && triple.second.isEmpty()) triple.second.append(name)
                        appendToolArguments(triple.third, argsPart)
                    }
                } else {
                    val singleFunc = delta?.optJSONObject("function_call")
                        ?: message?.optJSONObject("function_call")
                        ?: choice.optJSONObject("function_call")
                    if (singleFunc != null) {
                        val name = resolveToolName(singleFunc, null, "")
                        val argsPart = extractToolArgumentsString(singleFunc, null)
                        val triple = toolCallMap.getOrPut(0) {
                            Triple(StringBuilder(), StringBuilder(), StringBuilder())
                        }
                        if (name.isNotEmpty() && triple.second.isEmpty()) triple.second.append(name)
                        appendToolArguments(triple.third, argsPart)
                    }
                }
            } else {
                val topReasoning = extractContentText(json, "reasoning_content")
                    .ifEmpty { extractContentText(json, "reasoning") }
                    .ifEmpty { extractContentText(json, "thought") }
                if (topReasoning.isNotEmpty() && topReasoning != "null") {
                    currentStepReasoning.append(topReasoning)
                    fullAccumulatedReasoning.append(topReasoning)
                    onChunk(topReasoning, true)
                }

                val topContent = extractContentText(json, "content")
                    .ifEmpty { extractContentText(json, "text") }
                    .ifEmpty { extractContentText(json, "response") }
                if (topContent.isNotEmpty() && topContent != "null") {
                    onChunk(topContent, false)
                    currentStepContent.append(topContent)
                    fullAccumulatedContent.append(topContent)
                }

                val topTools = json.optJSONArray("tool_calls")
                if (topTools != null) {
                    for (i in 0 until topTools.length()) {
                        val norm = normalizeToolCall(topTools.getJSONObject(i))
                        if (norm.optJSONObject("function")?.optString("name")?.isNotEmpty() == true) {
                            toolCallsDetected.add(norm)
                        }
                    }
                } else {
                    val topSingleFunc = json.optJSONObject("function_call")
                    if (topSingleFunc != null) {
                        val norm = normalizeToolCall(topSingleFunc)
                        if (norm.optJSONObject("function")?.optString("name")?.isNotEmpty() == true) {
                            toolCallsDetected.add(norm)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "解析 SSE payload 块异常: ${e.message}")
        }
    }

    internal fun parseNonStreamResponse(
        fullJsonStr: String,
        currentStepReasoning: StringBuilder,
        currentStepContent: StringBuilder,
        fullAccumulatedReasoning: StringBuilder,
        fullAccumulatedContent: StringBuilder,
        toolCallsDetected: MutableList<JSONObject>,
        onChunk: (delta: String, isThinking: Boolean) -> Unit
    ) {
        val trimmed = fullJsonStr.trim()
        if (trimmed.isEmpty()) return

        try {
            if (trimmed.startsWith("{")) {
                val rootJson = JSONObject(trimmed)
                if (rootJson.has("error")) {
                    val errObj = rootJson.optJSONObject("error")
                    val errMsg = errObj?.optString("message", "") ?: rootJson.optString("error", "未知业务异常")
                    Log.w(TAG, "非流式返回业务错误: $errMsg")
                    return
                }

                val extractedReasoning: String
                val extractedContent: String

                val choices = rootJson.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    val choice = choices.getJSONObject(0)
                    val message = choice.optJSONObject("message")

                    extractedReasoning = if (message != null) {
                        extractContentText(message, "reasoning_content")
                            .ifEmpty { extractContentText(message, "reasoning") }
                            .ifEmpty { extractContentText(message, "thought") }
                    } else {
                        extractContentText(choice, "reasoning_content")
                            .ifEmpty { extractContentText(choice, "reasoning") }
                    }

                    extractedContent = if (message != null) {
                        extractContentText(message, "content")
                            .ifEmpty { extractContentText(message, "text") }
                    } else {
                        extractContentText(choice, "text")
                            .ifEmpty { extractContentText(choice, "content") }
                    }

                    val toolsArr = message?.optJSONArray("tool_calls") ?: choice.optJSONArray("tool_calls")
                    if (toolsArr != null) {
                        for (i in 0 until toolsArr.length()) {
                            val norm = normalizeToolCall(toolsArr.getJSONObject(i))
                            if (norm.optJSONObject("function")?.optString("name")?.isNotEmpty() == true) {
                                toolCallsDetected.add(norm)
                            }
                        }
                    } else {
                        val singleFunc = message?.optJSONObject("function_call") ?: choice.optJSONObject("function_call")
                        if (singleFunc != null) {
                            val norm = normalizeToolCall(singleFunc)
                            if (norm.optJSONObject("function")?.optString("name")?.isNotEmpty() == true) {
                                toolCallsDetected.add(norm)
                            }
                        }
                    }
                } else {
                    extractedReasoning = extractContentText(rootJson, "reasoning_content")
                        .ifEmpty { extractContentText(rootJson, "reasoning") }
                        .ifEmpty { extractContentText(rootJson, "thought") }

                    extractedContent = extractContentText(rootJson, "content")
                        .ifEmpty { extractContentText(rootJson, "text") }
                        .ifEmpty { extractContentText(rootJson, "response") }
                        .ifEmpty { extractContentText(rootJson, "result") }
                        .ifEmpty { extractContentText(rootJson, "output") }
                        .ifEmpty { extractContentText(rootJson, "answer") }

                    val topTools = rootJson.optJSONArray("tool_calls")
                    if (topTools != null) {
                        for (i in 0 until topTools.length()) {
                            val norm = normalizeToolCall(topTools.getJSONObject(i))
                            if (norm.optJSONObject("function")?.optString("name")?.isNotEmpty() == true) {
                                toolCallsDetected.add(norm)
                            }
                        }
                    } else {
                        val topSingleFunc = rootJson.optJSONObject("function_call")
                        if (topSingleFunc != null) {
                            val norm = normalizeToolCall(topSingleFunc)
                            if (norm.optJSONObject("function")?.optString("name")?.isNotEmpty() == true) {
                                toolCallsDetected.add(norm)
                            }
                        }
                    }
                }

                if (extractedReasoning.isNotBlank() && extractedReasoning != "null") {
                    currentStepReasoning.append(extractedReasoning)
                    fullAccumulatedReasoning.append(extractedReasoning)
                    onChunk(extractedReasoning, true)
                }

                if (extractedContent.isNotBlank() && extractedContent != "null") {
                    onChunk(extractedContent, false)
                    currentStepContent.append(extractedContent)
                    fullAccumulatedContent.append(extractedContent)
                }
            } else if (!trimmed.startsWith("<")) {
                onChunk(trimmed, false)
                currentStepContent.append(trimmed)
                fullAccumulatedContent.append(trimmed)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "解析整包 JSON 异常: ${e.message}", e)
            if (!trimmed.startsWith("<") && trimmed.isNotBlank()) {
                onChunk(trimmed, false)
                currentStepContent.append(trimmed)
                fullAccumulatedContent.append(trimmed)
            }
        }
    }

    private fun isValidJsonObject(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return false
        return try {
            JSONObject(trimmed)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun appendToolArguments(buf: StringBuilder, argsPart: String) {
        if (argsPart.isEmpty()) return
        val trimmedIncoming = argsPart.trim()
        val current = buf.toString().trim()
        if (current.isEmpty()) {
            buf.append(argsPart)
            return
        }
        if (isValidJsonObject(trimmedIncoming)) {
            val isRepeatedSnapshot = trimmedIncoming == current ||
                trimmedIncoming.startsWith(current) ||
                (isValidJsonObject(current) && current.startsWith(trimmedIncoming))
            if (isRepeatedSnapshot) {
                buf.setLength(0)
                buf.append(trimmedIncoming)
                return
            }
        }
        buf.append(argsPart)
    }

    internal fun stripTextualToolBlocks(content: String): String {
        if (content.isBlank()) return content
        var cleaned = content

        val codeBlockRegex = Regex("```(?:tool:)?([a-zA-Z0-9_]*)\\s*\\n([\\s\\S]*?)```")
        cleaned = codeBlockRegex.replace(cleaned) { match ->
            val label = match.groupValues[1].trim()
            val body = match.groupValues[2].trim()
            val isDirectTool = VALID_TOOL_NAMES.contains(label)
            val isJsonTool = (label.equals("json", ignoreCase = true) || label.isEmpty()) &&
                body.startsWith("{") && body.endsWith("}") &&
                run {
                    try {
                        val parsed = JSONObject(body)
                        val tn = parsed.optString("name", "")
                            .ifEmpty { parsed.optString("tool", "") }
                            .ifEmpty { parsed.optString("function", "") }
                        VALID_TOOL_NAMES.contains(tn)
                    } catch (_: Exception) {
                        false
                    }
                }
            if (isDirectTool || isJsonTool) "" else match.value
        }

        val tagRegex = Regex("<(?:tool_call|tool|action)>\\s*([\\s\\S]*?)\\s*</(?:tool_call|tool|action)>")
        cleaned = tagRegex.replace(cleaned, "")

        val reactRegex = Regex("Action:\\s*([a-zA-Z0-9_]+)\\s*\\n+Action Input:\\s*[\\s\\S]+?(?:\\n*(?=Thought|Observation|Action:)|$)")
        cleaned = reactRegex.replace(cleaned) { match ->
            val toolName = match.groupValues[1].trim()
            if (VALID_TOOL_NAMES.contains(toolName)) "" else match.value
        }

        return cleaned.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    internal fun normalizeToolCall(t: JSONObject): JSONObject {
        val rawId = if (!t.isNull("id")) t.optString("id", "").trim() else ""
        val id = if (rawId.isNotEmpty() && rawId != "null") {
            rawId
        } else {
            "call_gen_${System.currentTimeMillis()}_${generatedToolIdCounter.incrementAndGet()}"
        }
        val func = t.optJSONObject("function") ?: t.optJSONObject("function_call")
        val name = resolveToolName(func, t, id)
        val args = extractToolArgumentsString(func, t)

        return JSONObject().apply {
            put("id", id)
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("arguments", if (args.isNotBlank()) args else "{}")
            })
        }
    }

    internal fun extractContentText(jsonObj: JSONObject, key: String): String {
        if (jsonObj.isNull(key)) return ""
        val raw = jsonObj.opt(key) ?: return ""
        return when (raw) {
            is String -> raw
            is JSONArray -> {
                val sb = StringBuilder()
                for (i in 0 until raw.length()) {
                    val item = raw.optJSONObject(i)
                    if (item != null) {
                        if (isImageContentPart(item)) {
                            val url = extractImagePartUrl(item)
                            if (url.isNotBlank()) sb.append("\n\n![图片](").append(url).append(")\n\n")
                        } else {
                            val text = item.optString("text", "")
                            if (text.isNotEmpty()) sb.append(text)
                        }
                    } else {
                        sb.append(raw.optString(i, ""))
                    }
                }
                sb.toString()
            }
            is JSONObject -> {
                if (isImageContentPart(raw)) {
                    val url = extractImagePartUrl(raw)
                    if (url.isNotBlank()) "\n\n![图片]($url)\n\n" else ""
                } else {
                    raw.optString("text", "")
                }
            }
            else -> raw.toString()
        }
    }

    private fun isImageContentPart(part: JSONObject): Boolean {
        val type = part.optString("type", "").lowercase()
        if (type.contains("image")) return true
        if (type == "input_image" || type == "output_image") return true
        if (part.has("inlineData") || part.has("inline_data") || part.has("image_url")) return true
        return false
    }

    private fun extractImagePartUrl(part: JSONObject): String {
        part.optJSONObject("image_url")?.optString("url", "")?.takeIf { it.isNotBlank() }?.let { return it }
        part.optString("url", "").takeIf { it.isNotBlank() }?.let { return it }
        for (key in arrayOf("inlineData", "inline_data", "source", "image")) {
            val obj = part.optJSONObject(key) ?: continue
            obj.optString("url", "").takeIf { it.isNotBlank() }?.let { return it }
            val data = obj.optString("data", "")
            if (data.isNotBlank()) {
                val mime = obj.optString("mimeType", obj.optString("mime_type", "image/png"))
                return if (data.startsWith("data:")) data else "data:$mime;base64,$data"
            }
        }
        val direct = part.optString("data", "")
        if (direct.isNotBlank()) {
            val mime = part.optString("mimeType", part.optString("mime_type", "image/png"))
            return if (direct.startsWith("data:")) direct else "data:$mime;base64,$direct"
        }
        return ""
    }

    internal fun isToolParamRejected(errorBody: String): Boolean {
        val lower = errorBody.lowercase()
        return lower.contains("tools") ||
            lower.contains("tool_choice") ||
            lower.contains("function") ||
            lower.contains("unrecognized field") ||
            lower.contains("not supported") ||
            lower.contains("schema")
    }

    internal fun extractTextualToolCalls(content: String): List<JSONObject> {
        val results = mutableListOf<JSONObject>()

        val directCodeBlockRegex = Regex("```(?:tool:)?([a-zA-Z0-9_]+)\\s*\\n([\\s\\S]*?)```")
        for (match in directCodeBlockRegex.findAll(content)) {
            val label = match.groupValues[1].trim()
            val blockBody = match.groupValues[2].trim()

            if (VALID_TOOL_NAMES.contains(label) && blockBody.startsWith("{") && blockBody.endsWith("}")) {
                results.add(JSONObject().apply {
                    put("id", "call_txt_${System.currentTimeMillis()}_${results.size}")
                    put("type", "function")
                    put("function", JSONObject().apply {
                        put("name", label)
                        put("arguments", blockBody)
                    })
                })
            } else if ((label.equals("json", ignoreCase = true) || label.isEmpty()) && blockBody.startsWith("{") && blockBody.endsWith("}")) {
                try {
                    val parsed = JSONObject(blockBody)
                    val toolName = parsed.optString("name", "").ifEmpty { parsed.optString("tool", "") }.ifEmpty { parsed.optString("function", "") }
                    if (VALID_TOOL_NAMES.contains(toolName)) {
                        val argsObj = parsed.opt("arguments") ?: parsed.opt("parameters") ?: parsed.opt("params")
                        val argsStr = when (argsObj) {
                            is JSONObject -> argsObj.toString()
                            is String -> argsObj
                            null -> blockBody
                            else -> argsObj.toString()
                        }
                        results.add(JSONObject().apply {
                            put("id", "call_txt_${System.currentTimeMillis()}_${results.size}")
                            put("type", "function")
                            put("function", JSONObject().apply {
                                put("name", toolName)
                                put("arguments", argsStr)
                            })
                        })
                    }
                } catch (_: Exception) {}
            }
        }

        val tagRegex = Regex("<(?:tool_call|tool|action)>\\s*([\\s\\S]*?)\\s*</(?:tool_call|tool|action)>")
        for (match in tagRegex.findAll(content)) {
            val rawTag = match.groupValues[1].trim()
            try {
                val parsed = JSONObject(rawTag)
                val toolName = parsed.optString("name", "").ifEmpty { parsed.optString("tool", "") }.ifEmpty { parsed.optString("function", "") }
                if (VALID_TOOL_NAMES.contains(toolName)) {
                    val argsObj = parsed.opt("arguments") ?: parsed.opt("parameters") ?: parsed.opt("params")
                    val argsStr = when (argsObj) {
                        is JSONObject -> argsObj.toString()
                        is String -> argsObj
                        else -> "{}"
                    }
                    results.add(JSONObject().apply {
                        put("id", "call_txt_${System.currentTimeMillis()}_${results.size}")
                        put("type", "function")
                        put("function", JSONObject().apply {
                            put("name", toolName)
                            put("arguments", argsStr)
                        })
                    })
                }
            } catch (_: Exception) {}
        }

        val reactRegex = Regex("Action:\\s*([a-zA-Z0-9_]+)\\s*\\n+Action Input:\\s*([\\s\\S]+?)(?:\\n*(?:Thought|Observation|Action:|$))")
        for (match in reactRegex.findAll(content)) {
            val toolName = match.groupValues[1].trim()
            val inputStr = match.groupValues[2].trim()
            if (VALID_TOOL_NAMES.contains(toolName)) {
                val finalArgs = if (inputStr.startsWith("{") && inputStr.endsWith("}")) {
                    inputStr
                } else {
                    when (toolName) {
                        "execute_shell_command" -> JSONObject().put("command", inputStr).toString()
                        "web_search" -> JSONObject().put("query", inputStr).toString()
                        "select_target_host" -> JSONObject().put("hostId", inputStr.toIntOrNull() ?: 0).toString()
                        else -> "{}"
                    }
                }
                results.add(JSONObject().apply {
                    put("id", "call_txt_${System.currentTimeMillis()}_${results.size}")
                    put("type", "function")
                    put("function", JSONObject().apply {
                        put("name", toolName)
                        put("arguments", finalArgs)
                    })
                })
            }
        }

        return results
    }
}
