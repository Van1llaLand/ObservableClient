package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.StringWidget
import net.minecraft.client.gui.screens.ConfirmLinkScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.net.URI
import ru.moonlightproject.dev.Observable
import ru.moonlightproject.dev.net.C2SPacket
import kotlin.math.roundToInt

class ProfileScreen : Screen(Component.translatable("screen.observable.profile")) {

    sealed class Action {
        companion object {
            val DEFAULT = NewProfile(30)
            val UNAVAILABLE = ObservableStatus("text.observable.unavailable")
            val NO_PERMISSIONS = ObservableStatus("text.observable.no_permissions")
        }

        data class NewProfile(var duration: Int) : Action()

        data class TPSProfilerRunning(val endTime: Long) : Action()

        data object TPSProfilerCompleted : Action()

        data class ObservableStatus(val text: String) : Action()

        data class Custom(val text: String) : Action()

        val statusMsg
            get() =
                when (this) {
                    is NewProfile -> Component.translatable("text.observable.status.new", duration).string
                    is TPSProfilerRunning -> Component.translatable(
                        "text.observable.status.running",
                        "%.1f".format(java.util.Locale.ROOT,
                            ((endTime - System.currentTimeMillis()).toDouble() / 1e3).coerceAtLeast(0.0))
                    ).string
                    is TPSProfilerCompleted -> Component.translatable("text.observable.status.finished").string
                    is ObservableStatus -> Component.translatable(text).string
                    is Custom -> text
                }
    }

    var action: Action = Action.UNAVAILABLE
    var startBtn: Button? = null
    private var resultsBtn: Button? = null
    private var statusText: StringWidget? = null
    var sample = false

    private fun openLink(dest: String) {
        ConfirmLinkScreen.confirmLinkNow(this, URI(dest), true)
    }

    private fun button(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        component: Component,
        onPress: () -> Unit
    ): Button {
        val btn = Button.builder(component) { onPress() }.pos(x, y).size(width, height).build()
        return addRenderableWidget(btn)
    }

    override fun init() {
        super.init()

        val startBtn =
            button(
                0,
                (height - 152) / 2,
                100,
                20,
                Component.translatable("text.observable.profile_tps")
            ) {
                val request = action as? Action.NewProfile
                if (request != null && !Observable.CHANNEL.sendToServer(C2SPacket.InitTPSProfile(request.duration, sample))) {
                    action = Action.UNAVAILABLE
                    this.startBtn?.active = false
                }
            }
        startBtn.active = action is Action.NewProfile
        startBtn.x = width / 2 - startBtn.width - 4

        val settingsBtn =
            button(
                width / 2 + 4,
                startBtn.y,
                startBtn.width,
                startBtn.height,
                Component.translatable("screen.observable.client_settings")
            ) {
                Minecraft.getInstance().gui.setScreen(ResultsWindowsScreen(this, settingsFirst = true))
            }

        val samplerBtn =
            addRenderableWidget(
                BetterCheckbox(
                    startBtn.x,
                    startBtn.y + startBtn.height + 4,
                    settingsBtn.x + settingsBtn.width - startBtn.x,
                    20,
                    Component.translatable("text.observable.sampler"),
                    sample
                ) {
                    sample = it
                }
            )

        val longWidth = settingsBtn.x + settingsBtn.width - samplerBtn.x
        val smallWidth = longWidth / 3 - 2

        val overlayBtn =
            addRenderableWidget(
                BetterCheckbox(
                    samplerBtn.x,
                    samplerBtn.y + samplerBtn.height + 4,
                    samplerBtn.width,
                    20,
                    Component.translatable("text.observable.overlay"),
                    Overlay.enabled
                ) {
                    if (it) {
                        Overlay.load()
                    }
                    Overlay.enabled = it
                    ClientSettings.save()
                }
            )

        val resultsBtn = button(
            startBtn.x,
            overlayBtn.y + overlayBtn.height + 4,
            samplerBtn.width,
            20,
            Component.translatable("screen.observable.open_results")
        ) {
            Minecraft.getInstance().gui.setScreen(ResultsWindowsScreen(this))
        }
        resultsBtn.active = Observable.report != null
        this.resultsBtn = resultsBtn

        val auto = addRenderableWidget(
            BetterCheckbox(
                startBtn.x, resultsBtn.y + resultsBtn.height + 4, samplerBtn.width, 20,
                Component.translatable("text.observable.auto_open_results"), ClientSettings.autoOpen
            ) {
                ClientSettings.autoOpen = it
                ClientSettings.save()
            }
        )
        val learnBtn =
            button(
                startBtn.x,
                auto.y + auto.height + 4,
                smallWidth,
                20,
                Component.translatable("text.observable.docs")
            ) {
                openLink("https://github.com/tasgon/observable/wiki")
            }
        val helpBtn =
            button(
                learnBtn.x + learnBtn.width + 4,
                learnBtn.y,
                smallWidth,
                20,
                Component.translatable("text.observable.discord")
            ) {
                openLink("https://discord.gg/sfPbb3b5tF")
            }
        val donateBtn =
            button(
                helpBtn.x + helpBtn.width + 4,
                helpBtn.y,
                smallWidth,
                20,
                Component.translatable("text.observable.donate")
            ) {
                openLink("https://github.com/tasgon/observable/wiki/Support-this-project")
            }

        statusText = addRenderableWidget(
            StringWidget(
                startBtn.x,
                startBtn.y - font.lineHeight - 4,
                (settingsBtn.x + settingsBtn.width - startBtn.x).coerceAtLeast(1),
                font.lineHeight,
                Component.empty(),
                font
            )
        )
        updateStatusText()
        this.startBtn = startBtn
        Observable.CHANNEL.sendToServer(C2SPacket.RequestAvailability)
    }

    override fun isPauseScreen() = false

    override fun tick() {
        updateStatusText()
    }

    private fun updateStatusText() {
        statusText?.message = Component.literal(action.statusMsg)
        resultsBtn?.active = Observable.report != null
    }

    override fun mouseScrolled(d: Double, e: Double, f: Double, g: Double): Boolean {
        (action as? Action.NewProfile)?.apply {
            duration += g.roundToInt() * 5
            duration = this.duration.coerceIn(5, 60)
        }

        updateStatusText()
        return super.mouseScrolled(d, e, f, g)
    }
}
