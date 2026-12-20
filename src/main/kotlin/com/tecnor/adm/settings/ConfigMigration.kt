package com.tecnor.adm.settings

import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.logging.Logger

object ConfigMigration {
    @Synchronized
    fun setValue(file: Path, key: String, value: Any) {
        val yaml = YamlConfiguration().also { config -> Files.newBufferedReader(file).use { config.load(it) } }
        yaml.set(key, value)
        val temporary = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(temporary, yaml.saveToString())
        try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING) }
    }

    @Synchronized
    fun migrateAll(directory: Path, logger: Logger) {
        Files.createDirectories(directory)
        listOf("config.yml", "messages.yml", "hud.yml", "screens.yml", "lang/en.yml", "lang/it.yml").forEach { name ->
            val resource = ConfigMigration::class.java.getResourceAsStream("/$name") ?: return@forEach
            val defaults = resource.bufferedReader(Charsets.UTF_8).use { reader -> YamlConfiguration().also { it.load(reader) } }
            val file = directory.resolve(name)
            Files.createDirectories(file.parent)
            val current = YamlConfiguration()
            val exists = Files.isRegularFile(file)
            if (exists) Files.newBufferedReader(file).use(current::load)
            val changed = mutableListOf<String>()
            defaults.getValues(true).forEach { (key, value) ->
                if (value !is ConfigurationSection && !current.contains(key, true)) { current.set(key, value); changed.add(key) }
            }
            if ((current.getInt("config-version", 0)) < 1) { current.set("config-version", 1); changed.add("config-version") }
            if (name == "config.yml" && current.getString("server-id").isNullOrBlank()) {
                current.set("server-id", UUID.randomUUID().toString()); changed.add("server-id")
            }
            if (changed.isEmpty()) return@forEach
            if (exists) Files.copy(file, file.resolveSibling("${file.fileName}.bak-${System.currentTimeMillis()}"), StandardCopyOption.COPY_ATTRIBUTES)
            val temporary = file.resolveSibling("${file.fileName}.tmp")
            Files.writeString(temporary, current.saveToString())
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING) }
            logger.info("ADM migrated $name: added/managed ${changed.joinToString()}; existing user values preserved")
        }
    }
}