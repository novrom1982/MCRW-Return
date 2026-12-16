package ru.mcrealworld.mcrwreturn;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.PlayerClientBrandEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Plugin(
        id = "mcrw-return",
        name = "MCRW-Return",
        version = "1.0.2",
        description = "Возврат игроков MC Real World на последний игровой сервер + защита от модов на уровне прокси",
        authors = {"novrom1982"},
        dependencies = {
                @Dependency(id = "authmevelocity", optional = true)
        }
)
public class MCRWReturn {

    private static final String AUTH_SERVER_NAME = "auth";
    private static final String BYPASS_CLIENT_PERM = "sentryfix.bypass.client";

    private static final Set<String> ALLOWED_BRANDS = Set.of(
            "vanilla",
            "optifine"
    );

    private static final List<String> BLOCKED_BRAND_KEYWORDS = List.of(
            "fabric", "forge", "neoforge", "quilt", "liteloader", "rift",
            "labymod", "badlion", "lunar", "feather", "meteor", "wurst",
            "aristois", "impact", "baritone", "litematica", "cheat",
            "liquidbounce", "fdp", "xray", "freecam", "worldtools", "iris",
            "seedcracker", "xenon", "replaymod", "flashback", "autoclicker"
    );

    private static final List<String> BLOCKED_CHANNEL_PREFIXES = List.of(
            "fabric:", "fml:", "forge:", "neoforge:", "quilt:",
            "litematica:", "malilib:", "worldedit:", "wdl:",
            "xaerominimap:", "xaeroworldmap:", "journeymap:", "voxelmap:",
            "appleskin:", "labymod:", "badlion:", "lunar:", "inventoryprofiles",
            "meteor", "wurst", "liquidbounce", "fdp", "xray", "freecam",
            "worldtools", "iris", "itemscroller", "autototem", "cheatutils",
            "seedcracker", "xenon", "replaymod", "flashback", "accurateblockplacement"
    );

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataFile;
    private final Properties lastServers = new Properties();
    private final Set<UUID> handledSessions = ConcurrentHashMap.newKeySet();

    private Object authStore;
    private Method isLoggedMethod;

    @Inject
    public MCRWReturn(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataFile = dataDirectory.resolve("players.properties");
    }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        loadData();
        hookAuthMeVelocity();

        server.getChannelRegistrar().register(
                MinecraftChannelIdentifier.from("minecraft:register"),
                MinecraftChannelIdentifier.from("minecraft:brand")
        );

        CommandManager commandManager = server.getCommandManager();
        commandManager.register(
                commandManager.metaBuilder("mcrwreturn").plugin(this).build(),
                new ReturnCommand()
        );
        logger.info("MCRW-Return v1.0.2 запущен (возврат игроков + фильтр клиентов на Velocity). Записей: {}", lastServers.size());
    }

    // ==================== ФИЛЬТР КЛИЕНТОВ И МОДОВ НА VELOCITY ====================

    @Subscribe
    public void onClientBrand(PlayerClientBrandEvent event) {
        Player player = event.getPlayer();
        if (player.hasPermission(BYPASS_CLIENT_PERM)) {
            return;
        }

        String rawBrand = event.getBrand();
        if (rawBrand == null || rawBrand.isBlank()) {
            kickIllegalClient(player, "сторонние моды", "скрытый бренд клиента (null)");
            return;
        }

        String normalized = rawBrand.trim().toLowerCase(Locale.ROOT);
        for (String keyword : BLOCKED_BRAND_KEYWORDS) {
            if (normalized.contains(keyword)) {
                kickIllegalClient(player, formatClientDisplayName(keyword), "бренд: " + rawBrand);
                return;
            }
        }

        if (!ALLOWED_BRANDS.contains(normalized)) {
            kickIllegalClient(player, rawBrand, "нестандартный клиент: " + rawBrand);
        }
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!(event.getSource() instanceof Player player)) {
            return;
        }
        if (player.hasPermission(BYPASS_CLIENT_PERM)) {
            return;
        }

        String id = event.getIdentifier().getId().toLowerCase(Locale.ROOT);
        if (id.equals("minecraft:register") || id.equals("register")) {
            String payload = new String(event.getData(), StandardCharsets.UTF_8);
            for (String regChannel : payload.split("\0")) {
                if (regChannel.isBlank()) continue;
                String lower = regChannel.trim().toLowerCase(Locale.ROOT);
                for (String blocked : BLOCKED_CHANNEL_PREFIXES) {
                    if (lower.startsWith(blocked) || lower.contains(blocked)) {
                        String clean = blocked.replace(":", "");
                        kickIllegalClient(player, formatClientDisplayName(clean), "канал мода: " + regChannel.trim());
                        event.setResult(PluginMessageEvent.ForwardResult.handled());
                        return;
                    }
                }
            }
        }
    }

    private String formatClientDisplayName(String key) {
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "fabric" -> "Fabric";
            case "forge", "fml" -> "Forge";
            case "neoforge" -> "NeoForge";
            case "quilt" -> "Quilt";
            case "litematica" -> "Litematica";
            case "meteor" -> "Meteor Client";
            case "wurst" -> "Wurst";
            case "liquidbounce" -> "LiquidBounce";
            case "xray" -> "Xray";
            case "freecam" -> "Freecam";
            case "replaymod" -> "ReplayMod";
            case "flashback" -> "Flashback";
            default -> key.substring(0, 1).toUpperCase(Locale.ROOT) + key.substring(1);
        };
    }

    private void kickIllegalClient(Player player, String displayName, String logReason) {
        if (!player.isActive()) {
            return;
        }

        logger.warn("[ClientGuard] Заблокирован вход {} ({})", player.getUsername(), logReason);

        String rawText = "&5&lNC+\n&cВам запрещено использовать " + displayName + " на этом сервере!";
        Component kickMsg = LegacyComponentSerializer.legacyAmpersand().deserialize(rawText);
        player.disconnect(kickMsg);
    }
    // ==================== ЛОГИКА ВОЗВРАТА НА ПОСЛЕДНИЙ СЕРВЕР ====================

    private void hookAuthMeVelocity() {
        Optional<PluginContainer> pluginOpt = server.getPluginManager().getPlugin("authmevelocity");
        if (pluginOpt.isEmpty() || pluginOpt.get().getInstance().isEmpty()) {
            logger.warn("Плагин authmevelocity не найден! Автоматический перехват логина недоступен.");
            return;
        }

        Object pluginInstance = pluginOpt.get().getInstance().get();
        try {
            authStore = findAuthStore(pluginInstance, 2);
            if (authStore == null) {
                logger.warn("Не удалось найти VelocityAuthenticationStore.");
                return;
            }

            for (Method method : authStore.getClass().getDeclaredMethods()) {
                if (method.getReturnType() == boolean.class
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == String.class) {
                    String name = method.getName().toLowerCase(Locale.ROOT);
                    if (name.contains("logged") || name.contains("auth")) {
                        method.setAccessible(true);
                        isLoggedMethod = method;
                        break;
                    }
                }
            }

            if (isLoggedMethod != null) {
                logger.info("Успешно подключён перехват авторизации AuthMeVelocity (метод: {})", isLoggedMethod.getName());
            } else {
                logger.warn("Найден VelocityAuthenticationStore, но не найден метод проверки.");
            }
        } catch (Exception e) {
            logger.error("Ошибка при подключении к AuthMeVelocity", e);
        }
    }

    private Object findAuthStore(Object target, int depth) {
        if (target == null || depth < 0) {
            return null;
        }
        if (target.getClass().getName().endsWith("VelocityAuthenticationStore")) {
            return target;
        }
        Class<?> clazz = target.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                try {
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value != null && value.getClass().getName().startsWith("fr.xephi.authme")) {
                        Object found = findAuthStore(value, depth - 1);
                        if (found != null) {
                            return found;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
        return null;
    }

    private boolean isPlayerAuthenticated(String username) {
        if (authStore == null || isLoggedMethod == null) {
            return false;
        }
        try {
            Object res = isLoggedMethod.invoke(authStore, username.toLowerCase(Locale.ROOT));
            return Boolean.TRUE.equals(res);
        } catch (Exception e) {
            return false;
        }
    }

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String serverName = event.getServer().getServerInfo().getName();

        if (serverName.equalsIgnoreCase(AUTH_SERVER_NAME)) {
            if (event.getPreviousServer().isPresent()) {
                handledSessions.add(uuid);
                updateLastServer(uuid, serverName);
                return;
            }
            if (handledSessions.add(uuid)) {
                startAuthWatcher(player);
            }
            return;
        }

        handledSessions.add(uuid);
        updateLastServer(uuid, serverName);
    }

    private void updateLastServer(UUID uuid, String serverName) {
        String previous = lastServers.getProperty(uuid.toString());
        if (!serverName.equals(previous)) {
            lastServers.setProperty(uuid.toString(), serverName);
            saveData();
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        player.getCurrentServer().ifPresent(serverConnection -> {
            String currentServer = serverConnection.getServerInfo().getName();
            if (!currentServer.equalsIgnoreCase(AUTH_SERVER_NAME) || isPlayerAuthenticated(player.getUsername())) {
                updateLastServer(uuid, currentServer);
            }
        });

        handledSessions.remove(uuid);
    }

    private void startAuthWatcher(Player player) {
        String targetServerName = lastServers.getProperty(player.getUniqueId().toString());
        if (targetServerName == null || targetServerName.isBlank() || targetServerName.equalsIgnoreCase(AUTH_SERVER_NAME)) {
            return;
        }

        AtomicInteger attempts = new AtomicInteger(0);
        server.getScheduler().buildTask(this, task -> {
            if (!player.isActive() || attempts.incrementAndGet() > 240) {
                task.cancel();
                return;
            }

            Optional<String> currentServer = player.getCurrentServer().map(s -> s.getServerInfo().getName());
            if (currentServer.isEmpty() || !currentServer.get().equalsIgnoreCase(AUTH_SERVER_NAME)) {
                task.cancel();
                return;
            }

            if (isPlayerAuthenticated(player.getUsername())) {
                task.cancel();
                sendToLastServer(player);
            }
        }).delay(Duration.ofMillis(300)).repeat(Duration.ofMillis(250)).schedule();
    }

    private void sendToLastServer(Player player) {
        String targetServerName = lastServers.getProperty(player.getUniqueId().toString());
        if (targetServerName == null || targetServerName.isBlank() || targetServerName.equalsIgnoreCase(AUTH_SERVER_NAME)) {
            return;
        }

        Optional<RegisteredServer> targetServer = server.getServer(targetServerName);
        if (targetServer.isEmpty()) {
            logger.warn("Сервер '{}' для игрока {} не найден в velocity.toml", targetServerName, player.getUsername());
            return;
        }

        player.getCurrentServer().ifPresent(current -> {
            if (current.getServerInfo().getName().equalsIgnoreCase(AUTH_SERVER_NAME)) {
                logger.info("Возвращаем игрока {} на последний сервер: {}", player.getUsername(), targetServerName);
                player.createConnectionRequest(targetServer.get()).fireAndForget();
            }
        });
    }

    private class ReturnCommand implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            if (invocation.source() instanceof Player player) {
                sendToLastServer(player);
            }
        }
    }

    private synchronized void loadData() {
        try {
            if (Files.notExists(dataFile.getParent())) {
                Files.createDirectories(dataFile.getParent());
            }
            if (Files.exists(dataFile)) {
                try (InputStream in = Files.newInputStream(dataFile)) {
                    lastServers.load(in);
                }
            }
        } catch (IOException e) {
            logger.error("Не удалось загрузить players.properties", e);
        }
    }

    private synchronized void saveData() {
        try {
            if (Files.notExists(dataFile.getParent())) {
                Files.createDirectories(dataFile.getParent());
            }
            try (OutputStream out = Files.newOutputStream(dataFile)) {
                lastServers.store(out, "MC Real World - Last player servers");
            }
        } catch (IOException e) {
            logger.error("Не удалось сохранить players.properties", e);
        }
    }
}
