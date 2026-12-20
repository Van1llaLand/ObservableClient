package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import org.slf4j.LoggerFactory

object ClientSettings {
    var minRate = 0
    var maxBlockDist = 128
    var maxEntityDist = 128
    var normalized = true
    var maxEntityCount = 256
    var autoOpen = false
    var jade = true

    private val logger = LoggerFactory.getLogger("Observable")
    private val file: Path
        get() = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("observable.properties")

    fun load() {
        val options = Properties()
        try {
            if (Files.isRegularFile(file)) Files.newInputStream(file).use(options::load)
        } catch (error: Exception) {
            logger.warn("Could not read Observable settings", error)
        }
        fun int(key: String, default: Int, maximum: Int) =
            options.getProperty(key)?.toIntOrNull()?.coerceIn(0, maximum) ?: default
        fun boolean(key: String, default: Boolean) = options.getProperty(key)?.toBooleanStrictOrNull() ?: default
        minRate = int("minRate", minRate, 1_000_000)
        maxBlockDist = int("maxBlockDist", maxBlockDist, 4096)
        maxEntityDist = int("maxEntityDist", maxEntityDist, 4096)
        maxEntityCount = int("maxEntityCount", maxEntityCount, 4096)
        normalized = boolean("normalized", normalized)
        autoOpen = boolean("autoOpen", autoOpen)
        jade = boolean("jade", jade)
        Overlay.enabled = boolean("overlay", Overlay.enabled)
    }

    fun save() {
        val options = Properties().apply {
            setProperty("minRate", minRate.toString())
            setProperty("maxBlockDist", maxBlockDist.toString())
            setProperty("maxEntityDist", maxEntityDist.toString())
            setProperty("maxEntityCount", maxEntityCount.toString())
            setProperty("normalized", normalized.toString())
            setProperty("autoOpen", autoOpen.toString())
            setProperty("jade", jade.toString())
            setProperty("overlay", Overlay.enabled.toString())
        }
        try {
            writeProperties(file, options)
        } catch (error: Exception) {
            logger.warn("Could not store Observable settings", error)
        }
    }

    internal fun writeProperties(destination: Path, values: Properties) {
        Files.createDirectories(destination.parent)
        val temporary = Files.createTempFile(destination.parent, ".observable-", ".tmp")
        try {
            Files.newOutputStream(temporary).use { values.store(it, "Observable") }
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
