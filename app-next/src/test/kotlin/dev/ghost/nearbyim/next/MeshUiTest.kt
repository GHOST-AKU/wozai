package dev.ghost.nearbyim.next

import android.content.ComponentName
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextRange
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.mesh.MeshSnapshot
import dev.ghost.nearbyim.mesh.MeshMessage
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.ghost.nearbyim.ChatService
import dev.ghost.nearbyim.MainActivity
import org.junit.*
import org.junit.rules.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="zh-rCN-w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MeshUiTest {
    private val compose=createAndroidComposeRule<MainActivity>()
    @get:Rule val rules:TestRule=RuleChain.outerRule(object:ExternalResource(){
        override fun before(){val app=RuntimeEnvironment.getApplication();
            Shadows.shadowOf(app).declareComponentUnbindable(ComponentName(app,ChatService::class.java))
            Shadows.shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_BLUETOOTH_LE, true)
            org.robolectric.shadows.ShadowVMRuntime.setIs64Bit(true)
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build::class.java, "SUPPORTED_ABIS", arrayOf("arm64-v8a"))
        }
    }).around(compose)
    @Test fun unsentPublicTextSurvivesVisitingSettingsAndPrivateDevices() {
        compose.onNodeWithText("附近").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("未发出的公共消息")
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("附近").performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("未发出的公共消息")
        compose.onNodeWithTag("network-status").performClick()
        compose.onNodeWithContentDescription("返回附近").performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("未发出的公共消息")
    }

    @Test fun emojiPickerWorksInTheNearbyComposer() {
        compose.onNodeWithText("附近").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("附近")
        compose.onNode(hasSetTextAction()).performTextInputSelection(TextRange(1))
        compose.onNodeWithContentDescription("表情").assertIsDisplayed().performClick()
        compose.onNodeWithTag("emoji-dock").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onNodeWithText("😀").isDisplayed() }
        compose.onNodeWithText("😀").performClick()
        compose.onNodeWithContentDescription("键盘").performClick()
        compose.waitUntil(2_000) { !compose.onNodeWithTag("emoji-dock").isDisplayed() }
        compose.onNode(hasSetTextAction()).assertTextContains("附😀近")
    }
    @Test fun publicTimelineDisplaysNicknameOrFallsBackToOrigin() {
        compose.activity.setContent { NextTheme {
            MeshChatContent(MeshSnapshot(running = true, messages = listOf(
                MeshMessage("legacy", "旧版消息", "123456789abcdef0", 1, false, "received", 0),
                MeshMessage("named", "发送正文", "abcdef0123456789", 2, false, "received", 1, nickname = "小林 🐈"),
            )), "", false, {}, {}, {}, {})
        } }
        compose.onNodeWithText("小林 🐈").assertIsDisplayed()
        compose.onNodeWithText("发送正文").assertIsDisplayed()
        compose.onNodeWithText("123456789abc").assertIsDisplayed()
        compose.onNodeWithText("abcdef012345").assertDoesNotExist()
    }

    @Test fun nearbyReactionsAreGroupedByOriginOnTheOriginalBubble() {
        val original = MeshMessage("first", "你好", "alice", 0, false, "received", 0)
        fun react(id: String, sender: String, emoji: String) = original.copy(id = id, origin = sender,
            body = meshReactionText(original.id, original.body, emoji))
        val history = listOf(original, react("1", "bob", "😂"), react("2", "carol", "👍"), react("3", "bob", "👍"))
        compose.activity.setContent { NextTheme {
            MeshChatContent(MeshSnapshot(running = true, messages = history), "", false, {}, {}, {}, {})
        } }
        compose.onNodeWithText("你好").assertIsDisplayed()
        compose.onNodeWithText("😂").assertDoesNotExist()
        compose.onNodeWithText("👍").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed()
        compose.onNodeWithText("carol").assertDoesNotExist()
    }

    @Test fun sparsePublicTimelineStartsAtTheTopAndGrowsDownward() {
        val now = System.currentTimeMillis()
        val first = MeshMessage("first", "第一条消息", "peer", 0, false, "received", now, nickname = "林")
        val mesh = mutableStateOf(MeshSnapshot(running = true, neighbors = listOf("peer"), messages = listOf(first)))
        compose.activity.setContent { NextTheme {
            MeshChatContent(mesh.value, "", false, {}, {}, {}, {})
        } }
        fun top(text: String) = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        val timeline = compose.onNodeWithTag("mesh-timeline").fetchSemanticsNode().boundsInRoot
        val initialTop = top(first.body)
        Assert.assertTrue(initialTop < timeline.top + timeline.height / 4)

        val second = first.copy(id = "second", body = "第二条消息", own = true, state = "handed")
        compose.runOnIdle { mesh.value = mesh.value.copy(messages = listOf(first, second)) }
        Assert.assertEquals(initialTop, top(first.body), 1f)
        Assert.assertTrue(top(second.body) > top(first.body))
    }

    @Test fun dismissingTheNoticeDoesNotLaunchAndroidPermissions() {
        compose.onNodeWithText("附近").performClick()
        compose.onNodeWithText("设备权限").performClick()
        compose.onNodeWithText("先了解公共聊天").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        Assert.assertNull(Shadows.shadowOf(compose.activity).lastRequestedPermission)
        Assert.assertFalse(dev.ghost.nearbyim.mesh.MeshClient.state.value.running)
        Assert.assertTrue(dev.ghost.nearbyim.mesh.MeshReception.noticeSeen(compose.activity))
    }
    @Test fun nearbyOffersTransportsAndHistoryWithoutAReceptionOrRelaySwitch(){
        compose.onNodeWithText("附近").performClick()
        compose.onNodeWithTag("nearby-title").assertIsDisplayed().assertTextEquals("附近")
        compose.onNodeWithText("关闭接收").assertDoesNotExist()
        compose.onNodeWithContentDescription("聊天选项").performClick()
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        compose.onNodeWithText("蓝牙").assertExists()
        compose.onNodeWithText("临时历史 · 最多 200 条").assertExists()
    }
    @Test fun firstNoticeExplainsReceivingAndCanBeCanceledWithoutStarting(){
        var confirmed = false
        var dismissed = false
        compose.activity.setContent { NextTheme {
            MeshReceptionNotice(onConfirm = { confirmed = true }, onDismiss = { dismissed = true })
        } }
        compose.onNodeWithText(compose.activity.getString(R.string.mesh_receive_rule)).assertExists()
        compose.onNodeWithText("取消").performClick()
        Assert.assertTrue(dismissed)
        Assert.assertFalse(confirmed)
    }
    @Test fun publicChatKeepsProtocolStatesOutOfMessagesAndActions() {
        val messages = listOf("queued", "expired", "stopped_unconfirmed", "received", "handed").map { state ->
            MeshMessage(state, if (state == "handed") "hello" else "Message $state", "peer", 0, state != "received", state, 0)
        }
        compose.activity.setContent { NextTheme {
            MeshChatContent(MeshSnapshot(running = true, neighbors = listOf("peer"), messages = messages),
                "", false, {}, {}, {}, {})
        } }
        compose.onNodeWithTag("network-status").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, compose.activity.text("idle") + " · " +
                compose.activity.getString(R.string.mesh_neighbors, 1),
        ))
        val statusLabels = listOf(R.string.mesh_unknown, R.string.mesh_queued, R.string.mesh_expired,
            R.string.mesh_stopped, R.string.mesh_received, R.string.mesh_handed)
        fun assertNoProtocolStatus() {
            for (key in statusLabels) {
                compose.onNodeWithText(compose.activity.getString(key), substring = true).assertDoesNotExist()
            }
        }
        assertNoProtocolStatus()
        val message = compose.onNodeWithText("hello").assertIsDisplayed()
        compose.onNodeWithText("0 跳").assertDoesNotExist()
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            val file = java.io.File("build/reports/next-screenshots/public-chat-internal-fixture.png")
            file.parentFile!!.mkdirs()
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        message.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText(compose.activity.getString(R.string.next_copy_message)).assertIsDisplayed()
        assertNoProtocolStatus()
    }
    @Test fun chatOptionsOpenRetentionRules() {
        compose.onNodeWithText("附近").performClick()
        compose.onNodeWithText("临时历史 · 最多 200 条").assertDoesNotExist()
        compose.onNodeWithContentDescription("聊天选项").performClick()
        compose.onNodeWithText("临时历史 · 最多 200 条").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.mesh_history_rule)).assertIsDisplayed()
    }
    @Test
    @Config(qualifiers = "en-rUS-w640dp-h360dp")
    fun publicComposerRemainsReachableAtLargeFontInShortWindow() {
        compose.activity.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, 1.8f)
            ) { NextTheme { NextApp(NextState(), compose.activity) } }
        }
        compose.onNodeWithText("Nearby").performClick()
        compose.onNodeWithText("Say something…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
    }
    @Test fun diagnosticExportUsesSystemDocumentPickerWithTxtFile() {
        compose.onNodeWithText("附近").performClick()
        compose.onNodeWithContentDescription("聊天选项").performClick()
        compose.onNodeWithText("查看诊断").performScrollTo().performClick()
        compose.onNodeWithText("导出 TXT").performClick()
        val intent = Shadows.shadowOf(compose.activity).nextStartedActivityForResult.intent
        Assert.assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT, intent.action)
        Assert.assertEquals("text/plain", intent.type)
        Assert.assertTrue(intent.getStringExtra(android.content.Intent.EXTRA_TITLE)!!.endsWith(".txt"))
    }
    @Test fun privateDeviceControlsRemainAvailable(){
        compose.onNodeWithText("附近").performClick()
        compose.onNodeWithTag("network-status").performClick()
        compose.onNodeWithText("自动接收等待恢复").assertIsDisplayed()
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        compose.onNodeWithText("搜索设备").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回附近").performClick()
        compose.onNodeWithText("开启接收").assertDoesNotExist()
    }

    @Test fun meshBadgeReportsZeroOnlyWhenActiveAndFollowsLiveNeighbors() {
        val mesh = mutableStateOf(MeshSnapshot())
        val host = compose.activity
        host.setContent { NextTheme {
            MeshChatContent(mesh.value, "", false, {}, {}, {}, {})
        } }
        val network = compose.onNodeWithTag("network-status")
        fun description(count: Int?) = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            host.text("idle") + (count?.let { " · " + host.getString(R.string.mesh_neighbors, it) } ?: ""),
        )
        network.assert(description(null))
        compose.runOnIdle { mesh.value = MeshSnapshot(running = true) }
        network.assert(description(0))
        compose.runOnIdle { mesh.value = mesh.value.copy(neighbors = listOf("one", "two")) }
        network.assert(description(2))
        compose.runOnIdle { mesh.value = MeshSnapshot() }
        network.assert(description(null))
    }
}
