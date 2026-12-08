package firefly520.fireflymc.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import firefly520.fireflymc.ServerConfig;
import firefly520.fireflymc.network.AuthLockoutPayload;
import firefly520.fireflymc.network.PasswordPromptPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Type;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

/**
 * 本地玩家密码管理器
 * <p>
 * 按规范化玩家名绑定密码记录，用于离线模式防顶号。
 * 密码以 salted SHA-256 哈希存储，不保存明文。
 */
public class PlayerPasswordManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(PlayerPasswordManager.class);
    private static final PlayerPasswordManager INSTANCE = new PlayerPasswordManager();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type DATA_TYPE = new TypeToken<Map<String, PasswordRecord>>() {}.getType();
    private static final int SALT_BYTES = 32;

    private Map<String, PasswordRecord> passwords = new ConcurrentHashMap<>();
    private Path dataFile;
    private AuthFailureStore failureStore;

    // 待验证玩家会话：UUID -> 会话状态
    private final Map<UUID, AuthSession> pendingSessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timeoutExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "FireflyMC-PasswordAuth-Timeout");
        t.setDaemon(true);
        return t;
    });

    public static PlayerPasswordManager getInstance() {
        return INSTANCE;
    }

    // ========== 数据持久化 ==========

    public synchronized void load(MinecraftServer server) {
        this.dataFile = server.getServerDirectory().resolve("fireflymc_passwords.json");
        try {
            failureStore = new AuthFailureStore(server.getServerDirectory().resolve("fireflymc_auth_failures.json"), Clock.systemUTC());
        } catch (IOException e) {
            failureStore = null; // Fail closed rather than silently restore everyone's attempt budget.
            LOGGER.error("[FireflyMC] 加载服务端密码失败计数失败，拒绝密码认证", e);
        }
        if (Files.exists(dataFile)) {
            try {
                String json = Files.readString(dataFile);
                Map<String, PasswordRecord> loaded = GSON.fromJson(json, DATA_TYPE);
                if (loaded != null) {
                    this.passwords = new ConcurrentHashMap<>(loaded);
                }
                LOGGER.info("[FireflyMC] 已加载 {} 条密码记录", passwords.size());
            } catch (Exception e) {
                LOGGER.error("[FireflyMC] 加载密码记录失败", e);
            }
        }
    }

    private synchronized void saveData() {
        if (dataFile == null) return;
        try {
            String json = GSON.toJson(passwords);
            Files.writeString(dataFile, json);
        } catch (Exception e) {
            LOGGER.error("[FireflyMC] 保存密码记录失败", e);
        }
    }

    // ========== 密码操作 ==========

    private static String normalizeName(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static String generateSalt() {
        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);
        return HexFormat.of().formatHex(salt);
    }

    private static String hashPassword(String salt, String password) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((salt + password).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    public boolean hasPassword(ServerPlayer player) {
        return passwords.containsKey(normalizeName(player.getGameProfile().getName()));
    }

    public boolean hasPasswordByName(String playerName) {
        return passwords.containsKey(normalizeName(playerName));
    }

    public void setPassword(ServerPlayer player, String rawPassword) {
        String key = normalizeName(player.getGameProfile().getName());
        String salt = generateSalt();
        String hash = hashPassword(salt, rawPassword);
        PasswordRecord record = new PasswordRecord(
                hash, salt,
                Instant.now().toString(),
                Instant.now().toString(),
                player.getUUID().toString(),
                player.getGameProfile().getName()
        );
        passwords.put(key, record);
        saveData();
    }

    public boolean verifyPassword(ServerPlayer player, String rawPassword) {
        String key = normalizeName(player.getGameProfile().getName());
        PasswordRecord record = passwords.get(key);
        if (record == null) return false;
        String hash = hashPassword(record.salt, rawPassword);
        if (hash.equals(record.passwordHash)) {
            record.lastVerifiedAt = Instant.now().toString();
            record.lastSeenUuid = player.getUUID().toString();
            record.lastSeenName = player.getGameProfile().getName();
            saveData();
            return true;
        }
        return false;
    }

    public boolean resetPasswordByName(String playerName) {
        String key = normalizeName(playerName);
        PasswordRecord removed = passwords.remove(key);
        if (removed != null) {
            saveData();
            return true;
        }
        return false;
    }

    // ========== 验证会话管理 ==========

    /** Run before any custom login packets, including for clients without our payload channels. */
    public boolean checkLoginAllowed(ServerPlayer player) {
        try {
            return !rejectLockedPlayer(player);
        } catch (IOException e) {
            rejectUnavailableAuth(player, e);
            return false;
        }
    }

    /**
     * 开始密码验证流程：将玩家设为待验证状态并发送密码弹窗
     */
    public void startVerification(ServerPlayer player) {
        if (!ServerConfig.SERVER.playerAuthEnabled.get()) {
            return;
        }

        UUID uuid = player.getUUID();
        boolean isFirstTime = !hasPassword(player);
        int maxAttempts = ServerConfig.SERVER.playerAuthMaxAttempts.get();
        int remainingAttempts;
        try {
            if (rejectLockedPlayer(player)) return;
            remainingAttempts = failureStore.remainingAttempts(player.getGameProfile().getName(), maxAttempts);
        } catch (IOException e) {
            rejectUnavailableAuth(player, e);
            return;
        }
        String message = isFirstTime ? "请设置你的服务器密码（至少6位纯数字）" : "请输入你的服务器密码";

        cleanupPlayer(uuid); // Only session resources are replaced; identity failure records survive reconnects.
        AuthSession session = new AuthSession(player.connection, isFirstTime, remainingAttempts);
        pendingSessions.put(uuid, session);

        // 发送密码弹窗
        PacketDistributor.sendToPlayer(player, new PasswordPromptPayload(
                isFirstTime, message, remainingAttempts
        ));

        // 设置验证超时
        int timeout = ServerConfig.SERVER.playerAuthTimeoutSeconds.get();
        ScheduledFuture<?> timeoutTask = timeoutExecutor.schedule(() -> {
            player.server.execute(() -> {
                if (pendingSessions.get(uuid) == session) {
                    String kickMsg = ServerConfig.SERVER.playerAuthKickMessageTimeout.get();
                    player.connection.disconnect(Component.literal(kickMsg));
                    pendingSessions.remove(uuid);
                }
            });
        }, timeout, TimeUnit.SECONDS);
        session.timeoutFuture = timeoutTask;
    }

    /**
     * 处理密码提交
     * @return true 仅表示密码已验证成功；踢出、过期或无会话绝不授予认证。
     */
    public boolean handlePasswordSubmit(ServerPlayer player, String rawPassword) {
        try {
            return submitWithFailureBudget(player, rawPassword);
        } catch (IOException e) {
            rejectUnavailableAuth(player, e);
            return false;
        }
    }

    private boolean submitWithFailureBudget(ServerPlayer player, String rawPassword) throws IOException {
        UUID uuid = player.getUUID();
        AuthSession session = pendingSessions.get(uuid);
        if (session == null || session.connection != player.connection) {
            // 无待验证会话，忽略
            return false;
        }
        if (rejectLockedPlayer(player)) return false;

        // 客户端已做过格式校验，这里再做一次防御性检查
        if (!isValidPassword(rawPassword)) {
            sendRetryPrompt(player, session, "密码格式不正确，请输入至少6位纯数字");
            return false;
        }

        if (session.firstTime) {
            // 首次设置密码
            setPassword(player, rawPassword);
            completeVerification(player);
            player.sendSystemMessage(Component.literal("§a[FireflyMC] 密码设置成功！"));
            // 通知客户端关闭密码弹窗
            PacketDistributor.sendToPlayer(player, new PasswordPromptPayload(false, "", PasswordPromptPayload.AUTH_SUCCESS_SIGNAL));
            return true;
        } else {
            // 验证密码
            if (verifyPassword(player, rawPassword)) {
                completeVerification(player);
                // 通知客户端关闭密码弹窗
                PacketDistributor.sendToPlayer(player, new PasswordPromptPayload(false, "", PasswordPromptPayload.AUTH_SUCCESS_SIGNAL));
                return true;
            } else {
                session.remainingAttempts = failureStore.recordFailure(player.getGameProfile().getName(),
                        ServerConfig.SERVER.playerAuthMaxAttempts.get(), ServerConfig.SERVER.playerAuthLockoutMinutes.get());
                if (session.remainingAttempts <= 0) {
                    // 超过最大尝试次数：先下发限流信号，再踢出
                    int lockoutMinutes = ServerConfig.SERVER.playerAuthLockoutMinutes.get();
                    if (lockoutMinutes > 0 && player.connection.hasChannel(AuthLockoutPayload.TYPE)) {
                        PacketDistributor.sendToPlayer(player, new AuthLockoutPayload(lockoutMinutes));
                    }
                    String kickMsg = ServerConfig.SERVER.playerAuthKickMessageFailed.get();
                    player.connection.disconnect(Component.literal(kickMsg));
                    cleanupPlayer(uuid);
                    return false;
                } else {
                    sendRetryPrompt(player, session, "密码错误，请重新输入");
                    return false;
                }
            }
        }
    }

    private void sendRetryPrompt(ServerPlayer player, AuthSession session, String errorMessage) {
        // 先发送错误提示
        player.sendSystemMessage(Component.literal("§c" + errorMessage));
        // 再发送新的密码弹窗
        PacketDistributor.sendToPlayer(player, new PasswordPromptPayload(
                session.firstTime, errorMessage + "（剩余 " + session.remainingAttempts + " 次）",
                session.remainingAttempts
        ));
    }

    private void completeVerification(ServerPlayer player) throws IOException {
        failureStore.clearAfterSuccess(player.getGameProfile().getName());
        UUID uuid = player.getUUID();
        AuthSession session = pendingSessions.remove(uuid);
        if (session != null && session.timeoutFuture != null) {
            session.timeoutFuture.cancel(false);
        }
    }

    /** Always disconnect on the server; the optional payload is only a convenience for stock clients. */
    private boolean rejectLockedPlayer(ServerPlayer player) throws IOException {
        if (failureStore == null) throw new IOException("Server authentication failure store unavailable");
        long remaining = failureStore.remainingLockoutMillis(player.getGameProfile().getName());
        if (remaining <= 0) return false;
        cleanupPlayer(player.getUUID());
        int minutes = (int) Math.max(1, (remaining + 59_999) / 60_000);
        if (player.connection.hasChannel(AuthLockoutPayload.TYPE)) {
            PacketDistributor.sendToPlayer(player, new AuthLockoutPayload(minutes));
        }
        player.connection.disconnect(Component.literal("密码错误次数过多，请在 " + minutes + " 分钟后重试"));
        return true;
    }

    private void rejectUnavailableAuth(ServerPlayer player, IOException error) {
        failureStore = null; // A failed write must not leave an unpersisted reset usable on reconnect.
        LOGGER.error("[FireflyMC] 服务端密码失败计数不可用，拒绝密码认证", error);
        cleanupPlayer(player.getUUID());
        player.connection.disconnect(Component.literal("服务器密码认证数据不可用，请联系管理员"));
    }

    public boolean isPendingVerification(UUID uuid) {
        return pendingSessions.containsKey(uuid);
    }

    public void cleanupPlayer(UUID uuid) {
        AuthSession session = pendingSessions.remove(uuid);
        if (session != null && session.timeoutFuture != null) {
            session.timeoutFuture.cancel(false);
        }
    }

    public void shutdown() {
        timeoutExecutor.shutdownNow();
        pendingSessions.clear();
    }

    private static boolean isValidPassword(String password) {
        if (password == null || password.length() < 6 || password.length() > 32) return false;
        for (char c : password.toCharArray()) {
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    // ========== 内部数据类 ==========

    @SuppressWarnings("unused") // Gson serialization
    private static class PasswordRecord {
        String passwordHash;
        String salt;
        String createdAt;
        String lastVerifiedAt;
        String lastSeenUuid;
        String lastSeenName;

        public PasswordRecord() {}

        public PasswordRecord(String passwordHash, String salt, String createdAt,
                              String lastVerifiedAt, String lastSeenUuid, String lastSeenName) {
            this.passwordHash = passwordHash;
            this.salt = salt;
            this.createdAt = createdAt;
            this.lastVerifiedAt = lastVerifiedAt;
            this.lastSeenUuid = lastSeenUuid;
            this.lastSeenName = lastSeenName;
        }
    }

    private static class AuthSession {
        final net.minecraft.server.network.ServerGamePacketListenerImpl connection;
        final boolean firstTime;
        int remainingAttempts;
        ScheduledFuture<?> timeoutFuture;

        AuthSession(net.minecraft.server.network.ServerGamePacketListenerImpl connection, boolean firstTime, int remainingAttempts) {
            this.connection = connection;
            this.firstTime = firstTime;
            this.remainingAttempts = remainingAttempts;
        }
    }
}
