package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import org.slf4j.LoggerFactory

object ClientSettings {
    var minRate = 1000
    var maxBlockDist = 0
    var maxBlockChunks = 0
    var maxEntityDist = 0
    var normalized = true
    var maxEntityCount = 0
    var autoOpen = false
    var jade = true

    internal val numberOptions = listOf(
        ::minRate to 1_000_000,
        ::maxBlockDist to 4096,
        ::maxBlockChunks to 4096,
        ::maxEntityDist to 4096,
        ::maxEntityCount to 4096
    )
    internal val toggleOptions = listOf("normalize" to ::normalized, "jade" to ::jade)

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
        val oldDefaults = if (options.getProperty("settingsVersion") == null) {
            mapOf("minRate" to 0, "maxBlockDist" to 128, "maxEntityDist" to 128, "maxEntityCount" to 256)
        } else {
            emptyMap()
        }
        numberOptions.forEach { (property, maximum) ->
            val key = property.name
            val value = options.getProperty(key)?.toIntOrNull() ?: return@forEach
            if (value != oldDefaults[key]) property.set(value.coerceIn(0, maximum))
        }
        fun boolean(key: String, default: Boolean) = options.getProperty(key)?.toBooleanStrictOrNull() ?: default
        normalized = boolean("normalized", normalized)
        autoOpen = boolean("autoOpen", autoOpen)
        jade = boolean("jade", jade)
        Overlay.enabled = boolean("overlay", Overlay.enabled)
    }

    fun save() {
        val options = Properties().apply {
            setProperty("settingsVersion", "2")
            numberOptions.forEach { (property, _) -> setProperty(property.name, property.get().toString()) }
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
