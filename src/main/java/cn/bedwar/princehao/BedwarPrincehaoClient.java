package cn.bedwar.princehao;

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
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ThreadLocalRandom;

public final class BedwarPrincehaoClient implements ClientModInitializer {
    private static final String MOD_ID = "bedwar-princehao";
    private static final Path CONFIG_DIR = Path.of("config", MOD_ID);
    private static final Path KEY_FILE = CONFIG_DIR.resolve("按键触发文本.txt");
    private static final Path DEATH_FILE = CONFIG_DIR.resolve("死亡文本.txt");
    private static final Path CONFIG_FILE = CONFIG_DIR.resolve("config.properties");
    private static final KeyBinding.Category CATEGORY = KeyBinding.Category.create(Identifier.of(MOD_ID, "main"));
    private static final String DEFAULT_PREFIX = "!";
    private KeyBinding sendKey;
    private boolean wasDead;
    private List<String> keyMessages = List.of();
    private List<String> deathMessages = List.of();
    private ModConfig config = ModConfig.defaults();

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
            while (sendKey.wasPressed()) sendRandom(client, keyMessages, true);
            if (client.player == null) {
                wasDead = false;
                return;
            }
            boolean dead = client.player.isDead();
            ModConfig current = config;
            if (dead && !wasDead && current.autoSendDeathText) sendRandom(client, deathMessages, false);
            wasDead = dead;
        });
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("wangzihao")
                        .executes(context -> {
                            showStatus(context.getSource());
                            return 1;
                        })
                        .then(ClientCommandManager.literal("reload")
                                .executes(context -> {
                                    ensureDefaults();
                                    reloadAll();
                                    context.getSource().sendFeedback(Text.literal("起床战争王子豪配置与文本已重载。"));
                                    return 1;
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
                                            updateConfig(new ModConfig(prefix, config.deathTextPrefix,
                                                    config.keyTextPrefix, config.autoSendDeathText));
                                            context.getSource().sendFeedback(Text.literal("已设置前缀为: " + (prefix.isEmpty() ? "(空)" : prefix)));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("keyprefix")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(context -> {
                                            boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                            updateConfig(new ModConfig(config.prefix, config.deathTextPrefix,
                                                    enabled, config.autoSendDeathText));
                                            context.getSource().sendFeedback(Text.literal("按键文本前缀: " + enabled));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("deathprefix")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(context -> {
                                            boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                            updateConfig(new ModConfig(config.prefix, enabled,
                                                    config.keyTextPrefix, config.autoSendDeathText));
                                            context.getSource().sendFeedback(Text.literal("死亡文本前缀: " + enabled));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("autodeath")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                        .executes(context -> {
                                            boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                            updateConfig(new ModConfig(config.prefix, config.deathTextPrefix,
                                                    config.keyTextPrefix, enabled));
                                            context.getSource().sendFeedback(Text.literal("死亡文本自动发送: " + enabled));
                                            return 1;
                                        })))));
    }

    private void showStatus(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
        ModConfig current = config;
        source.sendFeedback(Text.literal("prefix=" + current.prefix
                + " | deathTextPrefix=" + current.deathTextPrefix
                + " | keyTextPrefix=" + current.keyTextPrefix
                + " | autoSendDeathText=" + current.autoSendDeathText));
    }

    private void updateConfig(ModConfig updated) {
        config = updated;
        saveConfig(updated);
    }

    private void reloadAll() {
        config = readConfig();
        keyMessages = readMessages(KEY_FILE);
        deathMessages = readMessages(DEATH_FILE);
    }

    private void sendRandom(MinecraftClient client, List<String> messages, boolean isKeyText) {
        if (client.player == null || client.getNetworkHandler() == null || messages.isEmpty()) return;
        String ownPlayerName = client.player.getName().getString();
        String message = messages.get(ThreadLocalRandom.current().nextInt(messages.size()))
                .replace("{自己的玩家名}", ownPlayerName);
        if (message.startsWith("/")) {
            client.getNetworkHandler().sendChatCommand(message.substring(1));
            return;
        }
        ModConfig current = config;
        boolean usePrefix = isKeyText ? current.keyTextPrefix : current.deathTextPrefix;
        client.getNetworkHandler().sendChatMessage((usePrefix ? current.prefix : "") + message);
    }

    private static ModConfig readConfig() {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(CONFIG_FILE, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            System.err.println("[起床战争王子豪] 无法读取配置，使用默认设置: " + e.getMessage());
        }
        return new ModConfig(
                properties.getProperty("prefix", DEFAULT_PREFIX).strip(),
                Boolean.parseBoolean(properties.getProperty("deathTextPrefix", "false")),
                Boolean.parseBoolean(properties.getProperty("keyTextPrefix", "true")),
                Boolean.parseBoolean(properties.getProperty("autoSendDeathText", "true")));
    }

    private static void saveConfig(ModConfig cfg) {
        try {
            Files.writeString(CONFIG_FILE, """
                    # 起床战争王子豪配置文件
                    # 普通聊天消息统一使用此自定义前缀。
                    prefix=%s
                    # 死亡文本发送时是否添加前缀
                    deathTextPrefix=%s
                    # 按键文本发送时是否添加前缀
                    keyTextPrefix=%s
                    # 是否启用死亡文本自动发送
                    autoSendDeathText=%s
                    """.formatted(cfg.prefix, cfg.deathTextPrefix, cfg.keyTextPrefix, cfg.autoSendDeathText),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[起床战争王子豪] 无法保存配置: " + e.getMessage());
        }
    }

    private static List<String> readMessages(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            System.err.println("[起床战争王子豪] 无法读取文本文件: " + e.getMessage());
            return List.of();
        }
    }

    private static void ensureDefaults() {
        try {
            Files.createDirectories(CONFIG_DIR);
            copyDefaultIfMissing("defaults/按键触发文本.txt", KEY_FILE);
            copyDefaultIfMissing("defaults/死亡文本.txt", DEATH_FILE);
            if (Files.notExists(CONFIG_FILE)) saveConfig(ModConfig.defaults());
        } catch (IOException e) {
            System.err.println("[起床战争王子豪] 无法创建配置文本: " + e.getMessage());
        }
    }

    private static void copyDefaultIfMissing(String resource, Path destination) throws IOException {
        if (Files.exists(destination)) return;
        try (var input = BedwarPrincehaoClient.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("缺失内置默认文本 " + resource);
            Files.copy(input, destination);
        }
    }

    private record ModConfig(String prefix, boolean deathTextPrefix, boolean keyTextPrefix,
                             boolean autoSendDeathText) {
        private static ModConfig defaults() {
            return new ModConfig(DEFAULT_PREFIX, false, true, true);
        }
    }
}
