package cn.bedwar.princehao;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

public final class BedwarPrincehaoClient implements ClientModInitializer {
    private static final String MOD_ID = "bedwar-princehao";
    private static final Path CONFIG_DIR = Path.of("config", MOD_ID);
    private static final Path CONFIG_FILE = CONFIG_DIR.resolve("config.json");
    private static final Path KEY_TEXT_FILE = CONFIG_DIR.resolve("按键触发文本.txt");
    private static final Path DEATH_TEXT_FILE = CONFIG_DIR.resolve("死亡文本.txt");
    private static final Path LEGACY_CONFIG_FILE = CONFIG_DIR.resolve("config.properties");
    private static final KeyBinding.Category CATEGORY = KeyBinding.Category.create(Identifier.of(MOD_ID, "main"));
    private static final String DEFAULT_PREFIX = "!";
    private static final long ATTACK_TRIGGER_WINDOW_MS = 15_000L;
    private static final int MAX_CHAT_LENGTH = 256;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final Map<UUID, Long> recentlyAttacked = new ConcurrentHashMap<>();
    private static final Map<Trigger, List<String>> triggerMessages = new EnumMap<>(Trigger.class);
    private static volatile ModConfig config = new ModConfig();
    private KeyBinding sendKey;
    private boolean wasDead;

    @Override
    public void onInitializeClient() {
        ensureDefaults();
        reloadAll();
        sendKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key." + MOD_ID + ".send_message",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_UNKNOWN,
                CATEGORY));
        registerCommands();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (sendKey.wasPressed()) sendTriggered(client, Trigger.KEY, null);
            if (client.player == null) {
                wasDead = false;
                return;
            }
            boolean dead = client.player.isDead();
            if (dead && !wasDead && config.autoSendDeathText) sendTriggered(client, Trigger.DEATH, null);
            wasDead = dead;
        });
    }

    /** Called by the interaction-manager mixin when the local player attacks an entity. */
    public static void onAttack(Entity target) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || target == null || target == client.player) return;
        long now = System.currentTimeMillis();
        recentlyAttacked.entrySet().removeIf(entry -> now - entry.getValue() > ATTACK_TRIGGER_WINDOW_MS);
        recentlyAttacked.put(target.getUuid(), now);
    }

    /** Called by the packet-handler mixin for entity status events (3 = death, 35 = totem). */
    public static void onEntityStatus(byte status, UUID entityId, String entityName, boolean isSelf) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return;
        client.execute(() -> processEntityStatus(status, entityId, entityName, isSelf));
    }

    private static void processEntityStatus(byte status, UUID entityId, String entityName, boolean isSelf) {
        ModConfig current = config;
        if (isSelf) {
            if (status == 35 && current.autoTotemDeathText) sendTriggered(MinecraftClient.getInstance(), Trigger.SELF_TOTEM, null);
            return;
        }
        Long attackedAt = recentlyAttacked.get(entityId);
        if (attackedAt == null) return;
        if (System.currentTimeMillis() - attackedAt > ATTACK_TRIGGER_WINDOW_MS) {
            recentlyAttacked.remove(entityId);
            return;
        }
        if (status == 35) {
            if (current.autoEnemyTotemKeyText) {
                sendTriggered(MinecraftClient.getInstance(), Trigger.ENEMY_TOTEM, entityName);
            }
        } else if (status == 3) {
            recentlyAttacked.remove(entityId);
            if (current.autoKillKeyText) {
                sendTriggered(MinecraftClient.getInstance(), Trigger.KILL, entityName);
            }
        }
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("wangzihao")
                        .executes(context -> {
                            showStatus(context.getSource());
                            return 1;
                        })
                        .then(ClientCommandManager.literal("reload")
                                .executes(context -> {
                                    ensureDefaults();
                                    String error = reloadAll();
                                    if (error != null) {
                                        context.getSource().sendError(Text.literal(error));
                                    } else {
                                        context.getSource().sendFeedback(Text.literal("起床战争王子豪配置与文本集已重载。"));
                                    }
                                    return error == null ? 1 : 0;
                                }))
                        .then(ClientCommandManager.literal("status")
                                .executes(context -> {
                                    showStatus(context.getSource());
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("prefix")
                                .then(ClientCommandManager.argument("prefix", StringArgumentType.greedyString())
                                        .executes(context -> {
                                            String prefix = StringArgumentType.getString(context, "prefix").strip();
                                            updateConfig(c -> c.prefix = prefix);
                                            context.getSource().sendFeedback(Text.literal("已设置前缀为: " + (prefix.isEmpty() ? "(空)" : prefix)));
                                            return 1;
                                        })))
                        .then(boolCommand("keyprefix", "按键文本前缀", (c, v) -> c.keyTextPrefix = v))
                        .then(boolCommand("deathprefix", "死亡文本前缀", (c, v) -> c.deathTextPrefix = v))
                        .then(boolCommand("autodeath", "死亡文本自动发送", (c, v) -> c.autoSendDeathText = v))
                        .then(boolCommand("autototem", "不死图腾死亡文本", (c, v) -> c.autoTotemDeathText = v))
                        .then(boolCommand("autokill", "击杀敌人按键文本", (c, v) -> c.autoKillKeyText = v))
                        .then(boolCommand("autoenemytotem", "敌方不死图腾按键文本", (c, v) -> c.autoEnemyTotemKeyText = v))));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> boolCommand(
            String literal, String label, java.util.function.BiConsumer<ModConfig, Boolean> setter) {
        return ClientCommandManager.literal(literal)
                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                        .executes(context -> {
                            boolean enabled = BoolArgumentType.getBool(context, "enabled");
                            updateConfig(c -> setter.accept(c, enabled));
                            context.getSource().sendFeedback(Text.literal(label + ": " + enabled));
                            return 1;
                        }));
    }

    private static void showStatus(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
        ModConfig current = config;
        source.sendFeedback(Text.literal("prefix=" + current.prefix
                + " | keyTextPrefix=" + current.keyTextPrefix
                + " | deathTextPrefix=" + current.deathTextPrefix
                + " | autoSendDeathText=" + current.autoSendDeathText
                + " | autoTotemDeathText=" + current.autoTotemDeathText
                + " | autoKillKeyText=" + current.autoKillKeyText
                + " | autoEnemyTotemKeyText=" + current.autoEnemyTotemKeyText));
        source.sendFeedback(Text.literal("textFiles=" + current.textFiles));
    }

    private static void updateConfig(Consumer<ModConfig> changer) {
        ModConfig copy = config.copy();
        changer.accept(copy);
        config = copy;
        saveConfig(copy);
    }

    /** Reloads config.json and every selected txt/json text file. Keeps the old state on failure. */
    private static String reloadAll() {
        try {
            String json = Files.readString(CONFIG_FILE, StandardCharsets.UTF_8);
            ModConfig loaded = parseConfig(json);
            Map<Trigger, List<String>> loadedMessages = loadTriggerMessages(loaded);
            config = loaded;
            triggerMessages.clear();
            triggerMessages.putAll(loadedMessages);
            return null;
        } catch (Exception e) {
            String message = "起床战争王子豪配置加载失败: " + e.getMessage();
            System.err.println("[" + message + "]");
            return message;
        }
    }

    private static Map<Trigger, List<String>> loadTriggerMessages(ModConfig cfg) throws IOException {
        Map<Trigger, List<String>> loaded = new EnumMap<>(Trigger.class);
        Map<Path, List<String>> cache = new LinkedHashMap<>();
        for (Trigger trigger : Trigger.values()) {
            String configured = cfg.textFiles.getOrDefault(trigger.key, trigger.defaultTextFile);
            if (configured == null || configured.isBlank()) {
                loaded.put(trigger, List.of());
                continue;
            }
            Path file = resolveTextFile(configured);
            List<String> messages = cache.get(file);
            if (messages == null) {
                messages = readTextSet(file);
                cache.put(file, messages);
            }
            loaded.put(trigger, messages);
        }
        return loaded;
    }

    private static Path resolveTextFile(String configured) {
        Path path = Path.of(configured);
        if (!path.isAbsolute()) path = CONFIG_DIR.resolve(path);
        return path.normalize();
    }

    private static List<String> readTextSet(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException("找不到文本文件: " + file);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        List<String> messages;
        if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json")) {
            JsonElement root;
            try {
                root = JsonParser.parseString(stripJsonc(text));
            } catch (JsonParseException e) {
                throw new IllegalArgumentException("JSON 文本文件语法错误 (" + file.getFileName() + "): " + e.getMessage());
            }
            JsonArray array;
            if (root.isJsonArray()) {
                array = root.getAsJsonArray();
            } else if (root.isJsonObject() && root.getAsJsonObject().has("messages")
                    && root.getAsJsonObject().get("messages").isJsonArray()) {
                array = root.getAsJsonObject().getAsJsonArray("messages");
            } else {
                throw new IllegalArgumentException("JSON 文本文件 (" + file.getFileName() + ") 必须是字符串数组，或包含 messages 字符串数组的对象");
            }
            List<String> lines = new ArrayList<>();
            for (JsonElement element : array) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("JSON 文本文件 (" + file.getFileName() + ") 只能包含字符串");
                }
                String line = element.getAsString().strip();
                if (!line.isEmpty()) lines.add(line);
            }
            messages = lines;
        } else {
            messages = splitLines(text);
        }
        if (messages.isEmpty()) throw new IllegalArgumentException("文本文件 " + file.getFileName() + " 至少需要一条非空文本");
        return messages;
    }

    private static void sendTriggered(MinecraftClient client, Trigger trigger, String victimName) {
        if (client.player == null || client.getNetworkHandler() == null) return;
        List<String> messages = triggerMessages.get(trigger);
        if (messages == null || messages.isEmpty()) return;
        String raw = messages.get(ThreadLocalRandom.current().nextInt(messages.size()));
        String message = applyPlaceholders(client, raw, trigger, victimName);
        if (message.isEmpty()) return;
        if (message.length() > MAX_CHAT_LENGTH) {
            System.err.println("[起床战争王子豪] 文本解析后超过 " + MAX_CHAT_LENGTH + " 字符，已跳过发送。");
            return;
        }
        if (message.startsWith("/")) {
            client.getNetworkHandler().sendChatCommand(message.substring(1));
            return;
        }
        ModConfig current = config;
        boolean usePrefix = trigger.usesDeathPrefix ? current.deathTextPrefix : current.keyTextPrefix;
        String finalMessage = (usePrefix ? current.prefix : "") + message;
        if (finalMessage.length() > MAX_CHAT_LENGTH) {
            System.err.println("[起床战争王子豪] 文本加前缀后超过 " + MAX_CHAT_LENGTH + " 字符，已跳过发送。");
            return;
        }
        client.getNetworkHandler().sendChatMessage(finalMessage);
    }

    private static String applyPlaceholders(MinecraftClient client, String raw, Trigger trigger, String victimName) {
        if (client.player == null || client.world == null) return raw;
        var player = client.player;
        String ownName = player.getName().getString();
        String displayName = player.getDisplayName().getString();
        String victim = victimName == null ? "" : victimName;
        String time = LocalTime.now().format(TIME_FORMAT);
        String date = LocalDate.now().format(DATE_FORMAT);
        String health = String.format(Locale.ROOT, "%.1f", player.getHealth());
        String maxHealth = String.format(Locale.ROOT, "%.1f", player.getMaxHealth());
        int x = (int) Math.floor(player.getX());
        int y = (int) Math.floor(player.getY());
        int z = (int) Math.floor(player.getZ());
        String posX = Integer.toString(x);
        String posY = Integer.toString(y);
        String posZ = Integer.toString(z);
        String worldName = client.world.getRegistryKey().getValue().toString();
        String serverName = client.getCurrentServerEntry() != null ? client.getCurrentServerEntry().address : "单人游戏";
        String triggerName = trigger.key;
        return raw
                .replace("{自己的玩家名}", ownName)
                .replace("%player:name%", ownName)
                .replace("{被击杀者名字}", victim)
                .replace("{目标名字}", victim)
                .replace("{时间}", time)
                .replace("%server:time%", time)
                .replace("{日期}", date)
                .replace("{血量}", health)
                .replace("{自己血量}", health)
                .replace("%player:health%", health)
                .replace("{最大血量}", maxHealth)
                .replace("%player:max_health%", maxHealth)
                .replace("{世界名}", worldName)
                .replace("%world:name%", worldName)
                .replace("{服务器名}", serverName)
                .replace("%server:name%", serverName)
                .replace("{X}", posX)
                .replace("%player:pos_x%", posX)
                .replace("{Y}", posY)
                .replace("%player:pos_y%", posY)
                .replace("{Z}", posZ)
                .replace("%player:pos_z%", posZ)
                .replace("{触发方式}", triggerName)
                .replace("%player:displayname%", displayName)
                .replace("%player:display_name%", displayName);
    }

    private static void ensureDefaults() {
        try {
            Files.createDirectories(CONFIG_DIR);
            if (Files.notExists(CONFIG_FILE)) {
                ModConfig defaults = new ModConfig();
                migrateLegacySettings(defaults);
                saveConfig(defaults);
            }
            ensureDefaultTextFiles();
            upgradeInlineConfigIfNeeded();
        } catch (Exception e) {
            System.err.println("[起床战争王子豪] 无法创建配置: " + e.getMessage());
        }
    }

    private static void ensureDefaultTextFiles() throws IOException {
        copyResourceIfMissing("defaults/按键触发文本.txt", KEY_TEXT_FILE);
        copyResourceIfMissing("defaults/死亡文本.txt", DEATH_TEXT_FILE);
    }

    private static void copyResourceIfMissing(String resource, Path destination) throws IOException {
        if (Files.exists(destination)) return;
        try (InputStream input = BedwarPrincehaoClient.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("缺失内置默认文本 " + resource);
            Files.copy(input, destination);
        }
    }

    /** Imports v1.1 settings when config.json does not exist yet; old txt files keep their names. */
    private static void migrateLegacySettings(ModConfig cfg) {
        try {
            if (Files.exists(LEGACY_CONFIG_FILE)) {
                Properties properties = new Properties();
                try (var reader = Files.newBufferedReader(LEGACY_CONFIG_FILE, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
                cfg.prefix = properties.getProperty("prefix", cfg.prefix);
                cfg.deathTextPrefix = Boolean.parseBoolean(properties.getProperty("deathTextPrefix", String.valueOf(cfg.deathTextPrefix)));
                cfg.keyTextPrefix = Boolean.parseBoolean(properties.getProperty("keyTextPrefix", String.valueOf(cfg.keyTextPrefix)));
                cfg.autoSendDeathText = Boolean.parseBoolean(properties.getProperty("autoSendDeathText", String.valueOf(cfg.autoSendDeathText)));
            }
        } catch (Exception e) {
            System.err.println("[起床战争王子豪] 导入 v1.1 旧设置失败，将使用默认设置: " + e.getMessage());
        }
    }

    /**
     * Converts the v1.2.0 config that kept textSets inline into separate JSON files.
     * The old config is backed up next to config.json before the new schema is written.
     */
    private static void upgradeInlineConfigIfNeeded() {
        try {
            String raw = Files.readString(CONFIG_FILE, StandardCharsets.UTF_8);
            JsonElement rootElement = JsonParser.parseString(stripJsonc(raw));
            if (!rootElement.isJsonObject()) return;
            JsonObject root = rootElement.getAsJsonObject();
            if (root.has("textFiles") || !root.has("textSets")) return;

            ModConfig migrated = readCommonSettings(root);
            Map<String, String> oldMapping = new LinkedHashMap<>();
            for (Trigger trigger : Trigger.values()) oldMapping.put(trigger.key, trigger.legacyDefaultTextSet);
            if (root.has("textSetMapping")) {
                JsonElement mappingElement = root.get("textSetMapping");
                if (!mappingElement.isJsonObject()) throw new IOException("旧 config.json 的 textSetMapping 不是对象");
                for (Map.Entry<String, JsonElement> entry : mappingElement.getAsJsonObject().entrySet()) {
                    if (isKnownTrigger(entry.getKey()) && entry.getValue().isJsonPrimitive()
                            && entry.getValue().getAsJsonPrimitive().isString()) {
                        oldMapping.put(entry.getKey(), entry.getValue().getAsString());
                    }
                }
            }

            Map<String, String> setFiles = new LinkedHashMap<>();
            int index = 0;
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("textSets").entrySet()) {
                if (!entry.getValue().isJsonArray()) throw new IOException("旧 config.json 的文本集 " + entry.getKey() + " 不是数组");
                List<String> lines = new ArrayList<>();
                for (JsonElement element : entry.getValue().getAsJsonArray()) {
                    if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                        String line = element.getAsString().strip();
                        if (!line.isEmpty()) lines.add(line);
                    }
                }
                if (lines.isEmpty()) continue;
                String base = sanitizeFileName(entry.getKey());
                if (base.isEmpty()) base = "set-" + (++index);
                String fileName = "textset-" + base + ".json";
                int suffix = 1;
                while (setFiles.containsValue(fileName) || Files.exists(CONFIG_DIR.resolve(fileName))) {
                    fileName = "textset-" + base + "-" + (++suffix) + ".json";
                }
                Files.writeString(CONFIG_DIR.resolve(fileName), buildTextSetJson(lines), StandardCharsets.UTF_8);
                setFiles.put(entry.getKey(), fileName);
            }
            for (Trigger trigger : Trigger.values()) {
                migrated.textFiles.put(trigger.key, setFiles.getOrDefault(oldMapping.get(trigger.key), ""));
            }
            Files.writeString(CONFIG_DIR.resolve("config.v1.2.0.bak.json"), raw, StandardCharsets.UTF_8);
            saveConfig(migrated);
            System.out.println("[起床战争王子豪] 已将 v1.2.0 的内联文本集迁移为独立 JSON 文件。");
        } catch (Exception e) {
            System.err.println("[起床战争王子豪] 迁移 v1.2.0 内联文本集失败: " + e.getMessage());
        }
    }

    private static String sanitizeFileName(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]", "-").replaceAll("-+", "-").replaceAll("^-|-$", "");
    }

    private static String buildTextSetJson(List<String> lines) {
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < lines.size(); i++) {
            sb.append("  ").append(quoteJson(lines.get(i))).append(i + 1 < lines.size() ? ",\n" : "\n");
        }
        return sb.append("]\n").toString();
    }

    private static List<String> splitLines(String text) {
        return text.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
    }

    private static ModConfig parseConfig(String raw) {
        JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(stripJsonc(raw));
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("JSON 语法错误: " + e.getMessage());
        }
        if (!rootElement.isJsonObject()) throw new IllegalArgumentException("配置根节点必须是 JSON 对象");
        JsonObject root = rootElement.getAsJsonObject();
        if (root.has("textSets") && !root.has("textFiles")) {
            throw new IllegalArgumentException("检测到旧版内联 textSets 配置；请重启游戏或检查 config.v1.2.0.bak.json");
        }
        ModConfig cfg = readCommonSettings(root);
        if (root.has("textFiles")) {
            JsonElement filesElement = root.get("textFiles");
            if (!filesElement.isJsonObject()) throw new IllegalArgumentException("\"textFiles\" 必须是对象");
            for (Map.Entry<String, JsonElement> entry : filesElement.getAsJsonObject().entrySet()) {
                if (!isKnownTrigger(entry.getKey())) {
                    throw new IllegalArgumentException("未知触发方式 \"" + entry.getKey() + "\"（可用: key, death, selfTotem, kill, enemyTotem）");
                }
                if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("textFiles 的 \"" + entry.getKey() + "\" 值必须是文件路径字符串");
                }
                cfg.textFiles.put(entry.getKey(), entry.getValue().getAsString());
            }
        }
        return cfg;
    }

    private static ModConfig readCommonSettings(JsonObject root) {
        ModConfig cfg = new ModConfig();
        cfg.prefix = getString(root, "prefix", cfg.prefix);
        cfg.keyTextPrefix = getBoolean(root, "keyTextPrefix", cfg.keyTextPrefix);
        cfg.deathTextPrefix = getBoolean(root, "deathTextPrefix", cfg.deathTextPrefix);
        cfg.autoSendDeathText = getBoolean(root, "autoSendDeathText", cfg.autoSendDeathText);
        cfg.autoTotemDeathText = getBoolean(root, "autoTotemDeathText", cfg.autoTotemDeathText);
        cfg.autoKillKeyText = getBoolean(root, "autoKillKeyText", cfg.autoKillKeyText);
        cfg.autoEnemyTotemKeyText = getBoolean(root, "autoEnemyTotemKeyText", cfg.autoEnemyTotemKeyText);
        return cfg;
    }

    private static boolean isKnownTrigger(String key) {
        for (Trigger trigger : Trigger.values()) if (trigger.key.equals(key)) return true;
        return false;
    }

    private static String getString(JsonObject root, String key, String fallback) {
        if (!root.has(key)) return fallback;
        JsonElement value = root.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("\"" + key + "\" 必须是字符串");
        }
        return value.getAsString();
    }

    private static boolean getBoolean(JsonObject root, String key, boolean fallback) {
        if (!root.has(key)) return fallback;
        JsonElement value = root.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("\"" + key + "\" 必须是 true 或 false");
        }
        return value.getAsBoolean();
    }

    /** Removes // and /* *\/ comments outside strings; standard JSON works unchanged too. */
    private static String stripJsonc(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                i += 2;
                while (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r') i++;
                if (i < text.length()) out.append(text.charAt(i));
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < text.length() && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                    if (text.charAt(i) == '\n' || text.charAt(i) == '\r') out.append(text.charAt(i));
                    i++;
                }
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static void saveConfig(ModConfig cfg) {
        try {
            Files.writeString(CONFIG_FILE, buildConfigJson(cfg), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[起床战争王子豪] 无法保存配置: " + e.getMessage());
        }
    }

    private static String buildConfigJson(ModConfig cfg) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  // 起床战争王子豪 v1.2.1 配置文件（UTF-8）\n");
        sb.append("  // 本文件是 JSONC：支持 // 单行注释和 /* ... */ 块注释，也兼容标准 JSON；数组最后一个元素后不要加逗号。\n");
        sb.append("  // 修改后执行 /wangzihao reload 重新加载；也可用 /wangzihao 系列指令热修改并自动保存。\n\n");
        sb.append("  // 普通聊天消息使用的自定义前缀；空字符串表示不加前缀。\n");
        sb.append("  \"prefix\": ").append(quoteJson(cfg.prefix)).append(",\n");
        sb.append("  // 按键文本/死亡文本是否添加前缀。\n");
        sb.append("  \"keyTextPrefix\": ").append(cfg.keyTextPrefix).append(",\n");
        sb.append("  \"deathTextPrefix\": ").append(cfg.deathTextPrefix).append(",\n\n");
        sb.append("  // 触发开关（默认值见行尾）。\n");
        sb.append("  // autoSendDeathText: 自己死亡时自动发送死亡文本，默认 true。\n");
        sb.append("  \"autoSendDeathText\": ").append(cfg.autoSendDeathText).append(",\n");
        sb.append("  // autoTotemDeathText: 自己触发不死图腾后发送死亡文本，默认 false。\n");
        sb.append("  \"autoTotemDeathText\": ").append(cfg.autoTotemDeathText).append(",\n");
        sb.append("  // autoKillKeyText: 击杀最近攻击过的敌人后发送按键文本，默认 false。\n");
        sb.append("  \"autoKillKeyText\": ").append(cfg.autoKillKeyText).append(",\n");
        sb.append("  // autoEnemyTotemKeyText: 自己攻击导致敌方触发不死图腾后发送按键文本，默认 false。\n");
        sb.append("  \"autoEnemyTotemKeyText\": ").append(cfg.autoEnemyTotemKeyText).append(",\n\n");
        sb.append("  // 每种触发方式选择一个独立文本文件（.txt 或 .json）；不是把文本写在本文件里。\n");
        sb.append("  // key=按键触发, death=死亡, selfTotem=自身不死图腾, kill=击杀敌人, enemyTotem=敌方不死图腾。\n");
        sb.append("  // 路径相对于本文件所在目录 config/bedwar-princehao/，可写子目录如 \"sets/kill.json\"。\n");
        sb.append("  // 同一个文件可被多种触发方式共用；留空字符串 \"\" 表示该触发方式不发送。\n");
        sb.append("  // .txt 文件：UTF-8，每行一条；空行和 # 开头的行忽略。\n");
        sb.append("  // .json 文件：UTF-8 JSON/JSONC，可以是字符串数组 [\"...\",\"...\"]，或 {\"messages\":[\"...\"]}。\n");
        sb.append("  //             至少包含 1 条非空字符串；每条文本解析后不超过 256 字符；触发时随机选一条。\n");
        sb.append("  // 以 / 开头的文本作为命令发送（不加前缀）；普通聊天遵循 keyTextPrefix / deathTextPrefix。\n");
        sb.append("  // 可用变量（{} 和 % 两种写法均由本模组本地替换，未知占位符原样保留）：\n");
        sb.append("  //   {自己的玩家名} / %player:name%          自己的游戏昵称\n");
        sb.append("  //   {被击杀者名字} / {目标名字}             击杀或敌方图腾的目标昵称；其他触发为空\n");
        sb.append("  //   {时间} / %server:time%                   本地时间 HH:mm:ss\n");
        sb.append("  //   {日期}                                   本地日期 yyyy-MM-dd\n");
        sb.append("  //   {血量} / {自己血量} / %player:health%    自己当前生命值\n");
        sb.append("  //   {最大血量} / %player:max_health%         自己最大生命值\n");
        sb.append("  //   {X} {Y} {Z} / %player:pos_x% 等          自己当前整数坐标\n");
        sb.append("  //   {世界名} / %world:name%                  维度 ID\n");
        sb.append("  //   {服务器名} / %server:name%               服务器地址（单人显示 单人游戏）\n");
        sb.append("  //   {触发方式}                               key/death/selfTotem/kill/enemyTotem\n");
        sb.append("  //   %player:displayname%                     自己带格式的显示名文本\n");
        sb.append("  // 兼容的是常用 Placeholder API 占位符的本地替换，不含其他服务端插件的自定义变量。\n");
        sb.append("  \"textFiles\": {\n");
        Trigger[] triggers = Trigger.values();
        for (int i = 0; i < triggers.length; i++) {
            Trigger trigger = triggers[i];
            sb.append("    ").append(quoteJson(trigger.key)).append(": ")
                    .append(quoteJson(cfg.textFiles.getOrDefault(trigger.key, trigger.defaultTextFile)));
            sb.append(i + 1 < triggers.length ? ",\n" : "\n");
        }
        sb.append("  }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String quoteJson(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    private enum Trigger {
        KEY("key", "按键触发文本.txt", "key", false),
        DEATH("death", "死亡文本.txt", "death", true),
        SELF_TOTEM("selfTotem", "死亡文本.txt", "death", true),
        KILL("kill", "按键触发文本.txt", "key", false),
        ENEMY_TOTEM("enemyTotem", "按键触发文本.txt", "key", false);

        private final String key;
        private final String defaultTextFile;
        private final String legacyDefaultTextSet;
        private final boolean usesDeathPrefix;

        Trigger(String key, String defaultTextFile, String legacyDefaultTextSet, boolean usesDeathPrefix) {
            this.key = key;
            this.defaultTextFile = defaultTextFile;
            this.legacyDefaultTextSet = legacyDefaultTextSet;
            this.usesDeathPrefix = usesDeathPrefix;
        }
    }

    private static final class ModConfig {
        String prefix = DEFAULT_PREFIX;
        boolean keyTextPrefix = true;
        boolean deathTextPrefix = false;
        boolean autoSendDeathText = true;
        boolean autoTotemDeathText = false;
        boolean autoKillKeyText = false;
        boolean autoEnemyTotemKeyText = false;
        Map<String, String> textFiles = new LinkedHashMap<>();

        ModConfig() {
            for (Trigger trigger : Trigger.values()) textFiles.put(trigger.key, trigger.defaultTextFile);
        }

        ModConfig copy() {
            ModConfig copy = new ModConfig();
            copy.prefix = prefix;
            copy.keyTextPrefix = keyTextPrefix;
            copy.deathTextPrefix = deathTextPrefix;
            copy.autoSendDeathText = autoSendDeathText;
            copy.autoTotemDeathText = autoTotemDeathText;
            copy.autoKillKeyText = autoKillKeyText;
            copy.autoEnemyTotemKeyText = autoEnemyTotemKeyText;
            copy.textFiles = new LinkedHashMap<>(textFiles);
            return copy;
        }
    }
}
