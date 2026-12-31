package cn.bedwar.princehao;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.world.entity.Entity;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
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
    private static final Path LEGACY_CONFIG_FILE = CONFIG_DIR.resolve("config.properties");
    private static final Path LEGACY_KEY_FILE = CONFIG_DIR.resolve("按键触发文本.txt");
    private static final Path LEGACY_DEATH_FILE = CONFIG_DIR.resolve("死亡文本.txt");
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
    private static final String DEFAULT_PREFIX = "!";
    private static final long ATTACK_TRIGGER_WINDOW_MS = 15_000L;
    private static final int MAX_CHAT_LENGTH = 256;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final Map<UUID, Long> recentlyAttacked = new ConcurrentHashMap<>();
    private static volatile ModConfig config = ModConfig.defaults();
    private KeyMapping sendKey;
    private boolean wasDead;

    @Override
    public void onInitializeClient() {
        ensureDefaults();
        reloadAll();
        sendKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key." + MOD_ID + ".send_message",
                InputConstants.UNKNOWN.getValue(),
                CATEGORY));
        registerCommands();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (sendKey.consumeClick()) sendTriggered(client, Trigger.KEY, null);
            if (client.player == null) {
                wasDead = false;
                return;
            }
            boolean dead = client.player.isDeadOrDying();
            if (dead && !wasDead && config.autoSendDeathText) sendTriggered(client, Trigger.DEATH, null);
            wasDead = dead;
        });
    }

    /** Called by the interaction-manager mixin when the local player attacks an entity. */
    public static void onAttack(Entity target) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || target == null || target == client.player) return;
        long now = System.currentTimeMillis();
        recentlyAttacked.entrySet().removeIf(entry -> now - entry.getValue() > ATTACK_TRIGGER_WINDOW_MS);
        recentlyAttacked.put(target.getUUID(), now);
    }

    /** Called by the packet-handler mixin for entity status events (3 = death, 35 = totem). */
    public static void onEntityStatus(byte status, UUID entityId, String entityName, boolean isSelf) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return;
        client.execute(() -> processEntityStatus(status, entityId, entityName, isSelf));
    }

    private static void processEntityStatus(byte status, UUID entityId, String entityName, boolean isSelf) {
        ModConfig current = config;
        if (isSelf) {
            if (status == 35 && current.autoTotemDeathText) sendTriggered(Minecraft.getInstance(), Trigger.SELF_TOTEM, null);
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
                sendTriggered(Minecraft.getInstance(), Trigger.ENEMY_TOTEM, entityName);
            }
        } else if (status == 3) {
            recentlyAttacked.remove(entityId);
            if (current.autoKillKeyText) {
                sendTriggered(Minecraft.getInstance(), Trigger.KILL, entityName);
            }
        }
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommands.literal("wangzihao")
                        .executes(context -> {
                            showStatus(context.getSource());
                            return 1;
                        })
                        .then(ClientCommands.literal("reload")
                                .executes(context -> {
                                    ensureDefaults();
                                    String error = reloadAll();
                                    if (error != null) {
                                        context.getSource().sendError(Component.literal(error));
                                    } else {
                                        context.getSource().sendFeedback(Component.literal("起床战争王子豪配置与文本集已重载。"));
                                    }
                                    return error == null ? 1 : 0;
                                }))
                        .then(ClientCommands.literal("status")
                                .executes(context -> {
                                    showStatus(context.getSource());
                                    return 1;
                                }))
                        .then(ClientCommands.literal("prefix")
                                .then(ClientCommands.argument("prefix", StringArgumentType.greedyString())
                                        .executes(context -> {
                                            String prefix = StringArgumentType.getString(context, "prefix").strip();
                                            updateConfig(c -> c.prefix = prefix);
                                            context.getSource().sendFeedback(Component.literal("已设置前缀为: " + (prefix.isEmpty() ? "(空)" : prefix)));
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
        return ClientCommands.literal(literal)
                .then(ClientCommands.argument("enabled", BoolArgumentType.bool())
                        .executes(context -> {
                            boolean enabled = BoolArgumentType.getBool(context, "enabled");
                            updateConfig(c -> setter.accept(c, enabled));
                            context.getSource().sendFeedback(Component.literal(label + ": " + enabled));
                            return 1;
                        }));
    }

    private static void showStatus(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
        ModConfig current = config;
        source.sendFeedback(Component.literal("prefix=" + current.prefix
                + " | keyTextPrefix=" + current.keyTextPrefix
                + " | deathTextPrefix=" + current.deathTextPrefix
                + " | autoSendDeathText=" + current.autoSendDeathText
                + " | autoTotemDeathText=" + current.autoTotemDeathText
                + " | autoKillKeyText=" + current.autoKillKeyText
                + " | autoEnemyTotemKeyText=" + current.autoEnemyTotemKeyText));
        source.sendFeedback(Component.literal("textSetMapping=" + current.textSetMapping));
    }

    private static void updateConfig(Consumer<ModConfig> changer) {
        ModConfig copy = config.copy();
        changer.accept(copy);
        config = copy;
        saveConfig(copy);
    }

    /** Reloads config.json. Returns an error message on failure and keeps the previously loaded config. */
    private static String reloadAll() {
        try {
            String json = Files.readString(CONFIG_FILE, StandardCharsets.UTF_8);
            ModConfig loaded = parseConfig(json);
            config = loaded;
            return null;
        } catch (Exception e) {
            String message = "起床战争王子豪配置加载失败: " + e.getMessage();
            System.err.println("[" + message + "]");
            return message;
        }
    }

    private static void sendTriggered(Minecraft client, Trigger trigger, String victimName) {
        if (client.player == null || client.getConnection() == null) return;
        ModConfig current = config;
        String setName = current.textSetMapping.get(trigger.key);
        List<String> messages = setName == null ? null : current.textSets.get(setName);
        if (messages == null || messages.isEmpty()) return;
        String raw = messages.get(ThreadLocalRandom.current().nextInt(messages.size()));
        String message = applyPlaceholders(client, raw, trigger, victimName);
        if (message.isEmpty()) return;
        if (message.length() > MAX_CHAT_LENGTH) {
            System.err.println("[起床战争王子豪] 文本解析后超过 " + MAX_CHAT_LENGTH + " 字符，已跳过发送。");
            return;
        }
        if (message.startsWith("/")) {
            client.getConnection().sendCommand(message.substring(1));
            return;
        }
        boolean usePrefix = trigger.usesDeathPrefix ? current.deathTextPrefix : current.keyTextPrefix;
        String finalMessage = (usePrefix ? current.prefix : "") + message;
        if (finalMessage.length() > MAX_CHAT_LENGTH) {
            System.err.println("[起床战争王子豪] 文本加前缀后超过 " + MAX_CHAT_LENGTH + " 字符，已跳过发送。");
            return;
        }
        client.getConnection().sendChat(finalMessage);
    }

    private static String applyPlaceholders(Minecraft client, String raw, Trigger trigger, String victimName) {
        if (client.player == null || client.level == null) return raw;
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
        String worldName = client.level.dimension().identifier().toString();
        String serverName = client.getCurrentServer() != null ? client.getCurrentServer().ip : "单人游戏";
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
                ModConfig defaults = ModConfig.defaults();
                migrateLegacy(defaults);
                saveConfig(defaults);
            }
        } catch (Exception e) {
            System.err.println("[起床战争王子豪] 无法创建配置: " + e.getMessage());
        }
    }

    /** Imports v1.1 settings and text files once when config.json does not exist yet. */
    private static void migrateLegacy(ModConfig cfg) {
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
            String keyText = readLegacyText(LEGACY_KEY_FILE);
            if (keyText != null) {
                List<String> lines = splitLines(keyText);
                if (!lines.isEmpty()) cfg.textSets.put("key", lines);
            }
            String deathText = readLegacyText(LEGACY_DEATH_FILE);
            if (deathText != null) {
                List<String> lines = splitLines(deathText);
                if (!lines.isEmpty()) cfg.textSets.put("death", lines);
            }
        } catch (Exception e) {
            System.err.println("[起床战争王子豪] 导入 v1.1 旧配置失败，将使用默认配置: " + e.getMessage());
        }
    }

    private static String readLegacyText(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static List<String> splitLines(String text) {
        return text.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
    }

    private static ModConfig defaultsFromResources() {
        ModConfig cfg = new ModConfig();
        cfg.textSets.put("key", readBundledLines("defaults/按键触发文本.txt"));
        cfg.textSets.put("death", readBundledLines("defaults/死亡文本.txt"));
        for (Trigger trigger : Trigger.values()) cfg.textSetMapping.put(trigger.key, trigger.defaultTextSet);
        return cfg;
    }

    private static List<String> readBundledLines(String resource) {
        try (InputStream input = BedwarPrincehaoClient.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("缺失内置默认文本 " + resource);
            return splitLines(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("[起床战争王子豪] 无法读取默认文本: " + e.getMessage());
            return List.of();
        }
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
        ModConfig cfg = new ModConfig();
        cfg.prefix = getString(root, "prefix", cfg.prefix);
        cfg.keyTextPrefix = getBoolean(root, "keyTextPrefix", cfg.keyTextPrefix);
        cfg.deathTextPrefix = getBoolean(root, "deathTextPrefix", cfg.deathTextPrefix);
        cfg.autoSendDeathText = getBoolean(root, "autoSendDeathText", cfg.autoSendDeathText);
        cfg.autoTotemDeathText = getBoolean(root, "autoTotemDeathText", cfg.autoTotemDeathText);
        cfg.autoKillKeyText = getBoolean(root, "autoKillKeyText", cfg.autoKillKeyText);
        cfg.autoEnemyTotemKeyText = getBoolean(root, "autoEnemyTotemKeyText", cfg.autoEnemyTotemKeyText);

        if (!root.has("textSets") || !root.get("textSets").isJsonObject()) {
            throw new IllegalArgumentException("缺少 \"textSets\" 对象（文本集）");
        }
        for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("textSets").entrySet()) {
            if (!entry.getValue().isJsonArray()) {
                throw new IllegalArgumentException("文本集 \"" + entry.getKey() + "\" 必须是字符串数组");
            }
            JsonArray array = entry.getValue().getAsJsonArray();
            List<String> lines = new ArrayList<>();
            for (JsonElement element : array) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("文本集 \"" + entry.getKey() + "\" 只能包含字符串");
                }
                String line = element.getAsString().strip();
                if (!line.isEmpty()) lines.add(line);
            }
            if (lines.isEmpty()) throw new IllegalArgumentException("文本集 \"" + entry.getKey() + "\" 至少需要一条非空文本");
            cfg.textSets.put(entry.getKey(), lines);
        }
        if (cfg.textSets.isEmpty()) throw new IllegalArgumentException("\"textSets\" 至少需要一个文本集");

        Map<String, String> defaults = new LinkedHashMap<>();
        for (Trigger trigger : Trigger.values()) defaults.put(trigger.key, trigger.defaultTextSet);
        if (root.has("textSetMapping")) {
            JsonElement mappingElement = root.get("textSetMapping");
            if (!mappingElement.isJsonObject()) throw new IllegalArgumentException("\"textSetMapping\" 必须是对象");
            for (Map.Entry<String, JsonElement> entry : mappingElement.getAsJsonObject().entrySet()) {
                if (!isKnownTrigger(entry.getKey())) {
                    throw new IllegalArgumentException("未知触发方式 \"" + entry.getKey() + "\"（可用: key, death, selfTotem, kill, enemyTotem）");
                }
                if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("textSetMapping 的 \"" + entry.getKey() + "\" 值必须是文本集名称字符串");
                }
                defaults.put(entry.getKey(), entry.getValue().getAsString());
            }
        }
        for (Trigger trigger : Trigger.values()) {
            String setName = defaults.get(trigger.key);
            if (setName == null || !cfg.textSets.containsKey(setName)) {
                throw new IllegalArgumentException("触发方式 \"" + trigger.key + "\" 指向的文本集 \"" + setName + "\" 不存在");
            }
        }
        cfg.textSetMapping = defaults;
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
        sb.append("  // 起床战争王子豪 v1.2 配置文件（UTF-8）\n");
        sb.append("  // 本文件是 JSONC：支持 // 单行注释和 /* ... */ 块注释，也兼容标准 JSON；数组最后一个元素后不要加逗号。\n");
        sb.append("  // 修改后执行 /wangzihao reload 重新加载；也可用 /wangzihao 系列指令热修改并自动保存。\n\n");
        sb.append("  // 普通聊天消息使用的自定义前缀；空字符串表示不加前缀。\n");
        sb.append("  \"prefix\": ").append(quoteJson(cfg.prefix)).append(",\n");
        sb.append("  // 按键文本/死亡文本是否添加前缀。\n");
        sb.append("  \"keyTextPrefix\": ").append(cfg.keyTextPrefix).append(",\n");
        sb.append("  \"deathTextPrefix\": ").append(cfg.deathTextPrefix).append(",\n\n");
        sb.append("  // 触发开关（默认值见行尾）。\n");
        sb.append("  // autoSendDeathText: 自己死亡时自动发送死亡文本集。\n");
        sb.append("  \"autoSendDeathText\": ").append(cfg.autoSendDeathText).append(",\n");
        sb.append("  // autoTotemDeathText: 自己触发不死图腾后发送死亡文本集，默认 false。\n");
        sb.append("  \"autoTotemDeathText\": ").append(cfg.autoTotemDeathText).append(",\n");
        sb.append("  // autoKillKeyText: 击杀最近攻击过的敌人后发送按键文本集，默认 false。\n");
        sb.append("  \"autoKillKeyText\": ").append(cfg.autoKillKeyText).append(",\n");
        sb.append("  // autoEnemyTotemKeyText: 自己攻击导致敌人触发不死图腾后发送按键文本集，默认 false。\n");
        sb.append("  \"autoEnemyTotemKeyText\": ").append(cfg.autoEnemyTotemKeyText).append(",\n\n");
        sb.append("  // 触发方式 -> 文本集名称（textSets 中的键）。\n");
        sb.append("  // key=按键触发, death=死亡, selfTotem=自身不死图腾, kill=击杀敌人, enemyTotem=敌方不死图腾。\n");
        sb.append("  // 每个触发方式都可以改成任意已存在的文本集；例如新增 \"killText\": [\"...\"] 后把下面的 \"kill\" 改为 \"killText\"。\n");
        sb.append("  \"textSetMapping\": {\n");
        Trigger[] triggers = Trigger.values();
        for (int i = 0; i < triggers.length; i++) {
            Trigger trigger = triggers[i];
            sb.append("    ").append(quoteJson(trigger.key)).append(": ")
                    .append(quoteJson(cfg.textSetMapping.getOrDefault(trigger.key, trigger.defaultTextSet)));
            sb.append(i + 1 < triggers.length ? ",\n" : "\n");
        }
        sb.append("  },\n\n");
        sb.append("  // 文本集：字符串数组；每个文本集至少 1 条非空文本，每条解析后不超过 256 字符。\n");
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
        sb.append("  \"textSets\": {\n");
        int setIndex = 0;
        for (Map.Entry<String, List<String>> entry : cfg.textSets.entrySet()) {
            sb.append("    ").append(quoteJson(entry.getKey())).append(": [\n");
            List<String> lines = entry.getValue();
            for (int i = 0; i < lines.size(); i++) {
                sb.append("      ").append(quoteJson(lines.get(i))).append(i + 1 < lines.size() ? ",\n" : "\n");
            }
            sb.append("    ]");
            sb.append(++setIndex < cfg.textSets.size() ? ",\n" : "\n");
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
        KEY("key", "key", false),
        DEATH("death", "death", true),
        SELF_TOTEM("selfTotem", "death", true),
        KILL("kill", "key", false),
        ENEMY_TOTEM("enemyTotem", "key", false);

        private final String key;
        private final String defaultTextSet;
        private final boolean usesDeathPrefix;

        Trigger(String key, String defaultTextSet, boolean usesDeathPrefix) {
            this.key = key;
            this.defaultTextSet = defaultTextSet;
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
        Map<String, String> textSetMapping = new LinkedHashMap<>();
        Map<String, List<String>> textSets = new LinkedHashMap<>();

        static ModConfig defaults() {
            return defaultsFromResources();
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
            copy.textSetMapping = new LinkedHashMap<>(textSetMapping);
            for (Map.Entry<String, List<String>> entry : textSets.entrySet()) {
                copy.textSets.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            return copy;
        }
    }
}
