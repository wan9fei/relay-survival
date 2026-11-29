package com.jhjack.relay.util;

import com.jhjack.relay.RelayMod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 世界重置：{@code /relay resetworld confirm <seed>} 会写一个"待重置"标记并停服；
 * 下次启动时（模组初始化阶段，世界还没加载）删掉整个世界目录、把新种子写进 server.properties，
 * 于是服务器会以**新种子**重新生成一个全新世界。
 */
public final class WorldResetter {

    private static final Path MARKER = Path.of("config", "relay-survival-reset.txt");
    private static final Path SERVER_PROPERTIES = Path.of("server.properties");

    private WorldResetter() {
    }

    /** 请求重置：记录种子并让服务器停下（真正的删除发生在下次启动前）。seed 为空 = 随机种子。 */
    public static boolean requestReset(String seed) {
        try {
            Files.createDirectories(MARKER.getParent());
            Files.writeString(MARKER, seed == null ? "" : seed.trim(), StandardCharsets.UTF_8);
            RelayMod.LOGGER.warn("[RelaySurvival] 已登记世界重置（新种子：{}）；服务器停止后，下次启动会生成全新世界",
                    seed == null || seed.isBlank() ? "随机" : seed);
            return true;
        } catch (IOException e) {
            RelayMod.LOGGER.error("[RelaySurvival] 写入重置标记失败", e);
            return false;
        }
    }

    public static boolean hasPendingReset() {
        return Files.exists(MARKER);
    }

    /** 找当前 JVM 的 java 可执行文件（ProcessHandle 拿不到时退回 java.home）。 */
    private static String resolveJavaExecutable() {
        String fromHandle = ProcessHandle.current().info().command().orElse(null);
        if (fromHandle != null && !fromHandle.isBlank()) {
            return fromHandle;
        }
        String home = System.getProperty("java.home");
        if (home == null || home.isBlank()) {
            return "java";
        }
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return Path.of(home, "bin", windows ? "java.exe" : "java").toString();
    }

    /**
     * 用**同样的 JVM 与启动参数**重启服务器进程（延迟 5 秒，等旧进程释放世界锁）。
     *
     * <p>删世界必须在服务器停止之后才能做，所以"重置世界"必然要重启；这里做到重启自动化：
     * 新进程启动时会在模组初始化阶段读到重置标记 → 删除旧世界 + 写入新种子 → 生成全新世界。
     *
     * @return 是否成功拉起新进程（失败则只会停服，需要手动启动）
     */
    public static boolean launchRestart() {
        try {
            List<String> parts = new ArrayList<>();
            parts.add(resolveJavaExecutable());
            // JVM 参数（-Xmx / -cp / -D… 都在这里，最可靠）
            try {
                parts.addAll(java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments());
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 读取 JVM 参数失败", t);
            }
            // 主类与程序参数：Windows 上 ProcessHandle 常常读不到，用系统属性兜底
            String sunCommand = System.getProperty("sun.java.command");
            if (sunCommand == null || sunCommand.isBlank()) {
                RelayMod.LOGGER.warn("[RelaySurvival] 拿不到 sun.java.command，无法自动重启（请手动启动服务器）");
                return false;
            }
            for (String piece : sunCommand.split(" ")) {
                if (!piece.isBlank()) {
                    parts.add(piece);
                }
            }
            if (parts.size() <= 1) {
                RelayMod.LOGGER.warn("[RelaySurvival] 启动参数为空，无法自动重启（请手动启动服务器）");
                return false;
            }
            StringBuilder joined = new StringBuilder();
            for (String part : parts) {
                if (joined.length() > 0) {
                    joined.append(' ');
                }
                joined.append(part.contains(" ") ? '"' + part + '"' : part);
            }

            boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
            List<String> command = windows
                    ? List.of("cmd", "/c", "timeout /t 5 /nobreak >nul & " + joined)
                    : List.of("sh", "-c", "sleep 5; exec " + joined);

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(Path.of("").toAbsolutePath().toFile());
            builder.inheritIO();
            builder.start();
            RelayMod.LOGGER.warn("[RelaySurvival] 已安排自动重启（5 秒后由 {} 拉起新进程，共 {} 个参数）",
                    windows ? "cmd" : "sh", parts.size() - 1);
            return true;
        } catch (Throwable t) {
            RelayMod.LOGGER.error("[RelaySurvival] 自动重启失败，请手动启动服务器", t);
            return false;
        }
    }

    /** 在模组初始化时调用：如果存在待重置标记，删世界 + 改种子。 */
    public static void applyPendingReset() {
        if (!Files.exists(MARKER)) {
            return;
        }
        String seed = "";
        try {
            seed = Files.readString(MARKER, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            RelayMod.LOGGER.error("[RelaySurvival] 读取重置标记失败，已取消重置", e);
            deleteMarker();
            return;
        }
        try {
            if (!Files.exists(SERVER_PROPERTIES)) {
                RelayMod.LOGGER.warn("[RelaySurvival] 找不到 server.properties，跳过世界重置（可能是客户端环境）");
                deleteMarker();
                return;
            }
            String levelName = readProperty("level-name");
            if (levelName == null || levelName.isBlank()) {
                levelName = "world";
            }
            Path worldDir = Path.of(levelName);
            if (Files.exists(worldDir)) {
                long deleted = deleteRecursively(worldDir);
                RelayMod.LOGGER.warn("[RelaySurvival] 世界重置：已删除 {}（{} 个文件/目录）", worldDir.toAbsolutePath(), deleted);
            } else {
                RelayMod.LOGGER.warn("[RelaySurvival] 世界重置：目录 {} 不存在，跳过删除", worldDir.toAbsolutePath());
            }
            if (!seed.isEmpty()) {
                writeProperty("level-seed", seed);
                RelayMod.LOGGER.warn("[RelaySurvival] 世界重置：level-seed 已设为 {}", seed);
            } else {
                clearProperty("level-seed");
                RelayMod.LOGGER.warn("[RelaySurvival] 世界重置：已清空 level-seed（本次使用随机种子）");
            }
            RelayMod.LOGGER.warn("[RelaySurvival] 世界重置完成，本次启动将生成全新世界");
        } catch (Throwable t) {
            RelayMod.LOGGER.error("[RelaySurvival] 世界重置失败", t);
        } finally {
            deleteMarker();
        }
    }

    private static void deleteMarker() {
        try {
            Files.deleteIfExists(MARKER);
        } catch (IOException e) {
            RelayMod.LOGGER.warn("[RelaySurvival] 删除重置标记失败", e);
        }
    }

    private static long deleteRecursively(Path root) throws IOException {
        long[] count = {0};
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
                count[0]++;
            }
        }
        return count[0];
    }

    private static String readProperty(String key) throws IOException {
        for (String line : Files.readAllLines(SERVER_PROPERTIES, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith(key + "=")) {
                return trimmed.substring(key.length() + 1);
            }
        }
        return null;
    }

    private static void clearProperty(String key) throws IOException {
        List<String> lines = Files.readAllLines(SERVER_PROPERTIES, StandardCharsets.UTF_8);
        lines.removeIf(line -> line.trim().startsWith(key + "="));
        Files.write(SERVER_PROPERTIES, lines, StandardCharsets.UTF_8);
    }

    private static void writeProperty(String key, String value) throws IOException {
        List<String> lines = Files.readAllLines(SERVER_PROPERTIES, StandardCharsets.UTF_8);
        boolean replaced = false;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().startsWith(key + "=")) {
                lines.set(i, key + "=" + value);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            lines.add(key + "=" + value);
        }
        Files.write(SERVER_PROPERTIES, lines, StandardCharsets.UTF_8);
    }
}
