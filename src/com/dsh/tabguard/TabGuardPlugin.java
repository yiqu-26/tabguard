package com.dsh.tabguard;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import net.minecraft.server.v1_8_R3.PacketPlayInTabComplete;
import net.minecraft.server.v1_8_R3.PacketPlayOutTabComplete;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * TabGuard - 防止玩家通过 Tab 补全窥探服务器插件/指令
 *
 * 规则：
 *  - 白名单里的指令（如 /pay）补全完全放行
 *  - 其他指令：只保留“在线玩家名字”的补全，其余全部清空
 *  - 拥有 tabguard.bypass 权限（默认 OP）不受限制
 */
public class TabGuardPlugin extends JavaPlugin implements Listener {

    private final Set<String> whitelist = new HashSet<String>();
    private final Map<UUID, String> lastText = new ConcurrentHashMap<UUID, String>();
    private final Set<String> onlineNames = ConcurrentHashMap.newKeySet();
    private boolean keepPlayerNames = true;
    private boolean debug = true;
    private String bypassPermission = "tabguard.bypass";

    @Override
    public void onEnable() {
        copyResource("config.yml");
        loadConfig();
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("tabguard").setExecutor(new TabGuardCommand());
        getCommand("tabguard").setTabCompleter(new TabGuardCommand());
        for (Player p : Bukkit.getOnlinePlayers()) {
            onlineNames.add(p.getName().toLowerCase(Locale.ROOT));
            install(p);
        }
        getLogger().info("TabGuard enabled: " + whitelist.size() + " whitelisted commands");
    }

    private void copyResource(String name) {
        File f = new File(getDataFolder(), name);
        if (f.exists()) {
            return;
        }
        java.io.InputStream in = getResource(name);
        if (in == null) {
            return;
        }
        try {
            getDataFolder().mkdirs();
            java.nio.file.Files.copy(in, f.toPath());
            in.close();
        } catch (Exception e) {
            getLogger().warning("无法写出默认配置 " + name);
        }
    }

    public void loadConfig() {
        whitelist.clear();
        File f = new File(getDataFolder(), "config.yml");
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(new InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8));
        } catch (Exception e) {
            getLogger().warning("读取 config.yml 失败: " + e.getMessage());
        }
        for (String s : yaml.getStringList("whitelist")) {
            if (s != null && !s.trim().isEmpty()) {
                whitelist.add(s.trim().toLowerCase(Locale.ROOT));
            }
        }
        keepPlayerNames = yaml.getBoolean("keep-player-names", true);
        debug = yaml.getBoolean("debug", true);
        bypassPermission = yaml.getString("bypass-permission", "tabguard.bypass");
    }

    public Set<String> getWhitelist() {
        return whitelist;
    }

    public boolean isKeepPlayerNames() {
        return keepPlayerNames;
    }

    public String getBypassPermission() {
        return bypassPermission;
    }

    // ---------------- netty 注入 ----------------

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        onlineNames.add(event.getPlayer().getName().toLowerCase(Locale.ROOT));
        install(event.getPlayer());
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        onlineNames.remove(event.getPlayer().getName().toLowerCase(Locale.ROOT));
        lastText.remove(event.getPlayer().getUniqueId());
    }

    private io.netty.channel.Channel channel(Player p) throws Exception {
        Object handle = p.getClass().getMethod("getHandle").invoke(p);
        Object conn = handle.getClass().getField("playerConnection").get(handle);
        Object nm = conn.getClass().getField("networkManager").get(conn);
        return (io.netty.channel.Channel) nm.getClass().getField("channel").get(nm);
    }

    private void install(Player p) {
        try {
            ChannelPipeline pipeline = channel(p).pipeline();
            // inbound 解码后才是 Packet：挂在 decoder 之后
            if (pipeline.get("tabguard_in") == null) {
                if (pipeline.get("decoder") != null) {
                    pipeline.addAfter("decoder", "tabguard_in", new Inbound(this, p));
                } else {
                    pipeline.addFirst("tabguard_in", new Inbound(this, p));
                }
            }
            // outbound：要赶在 encoder 把 Packet 编码成字节之前，所以挂在 encoder 之后
            if (pipeline.get("tabguard_out") == null) {
                if (pipeline.get("encoder") != null) {
                    pipeline.addAfter("encoder", "tabguard_out", new Outbound(this, p));
                } else {
                    pipeline.addFirst("tabguard_out", new Outbound(this, p));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 记录玩家这次 Tab 补全的原始文本 */
    static class Inbound extends ChannelInboundHandlerAdapter {
        private static Field TEXT;
        private final TabGuardPlugin plugin;
        private final Player player;

        Inbound(TabGuardPlugin plugin, Player player) {
            this.plugin = plugin;
            this.player = player;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            try {
                if (msg instanceof PacketPlayInTabComplete) {
                    if (TEXT == null) {
                        TEXT = PacketPlayInTabComplete.class.getDeclaredField("a");
                        TEXT.setAccessible(true);
                    }
                    String text = (String) TEXT.get(msg);
                    plugin.lastText.put(player.getUniqueId(), text == null ? "" : text);
                }
            } catch (Throwable ignored) {
            }
            super.channelRead(ctx, msg);
        }
    }

    /** 过滤服务端返回的补全结果 */
    static class Outbound extends ChannelDuplexHandler {
        private static Field COMPLETIONS;
        private final TabGuardPlugin plugin;
        private final Player player;

        Outbound(TabGuardPlugin plugin, Player player) {
            this.plugin = plugin;
            this.player = player;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            try {
                if (msg instanceof PacketPlayOutTabComplete) {
                    PacketPlayOutTabComplete packet = (PacketPlayOutTabComplete) msg;
                    if (COMPLETIONS == null) {
                        COMPLETIONS = PacketPlayOutTabComplete.class.getDeclaredField("a");
                        COMPLETIONS.setAccessible(true);
                    }
                    String[] original = (String[]) COMPLETIONS.get(packet);
                    String text = plugin.lastText.get(player.getUniqueId());
                    boolean whitelisted = plugin.isWhitelisted(text);
                    if (!player.hasPermission(plugin.getBypassPermission()) && !whitelisted) {
                        String[] filtered = plugin.filterCompletions(original);
                        COMPLETIONS.set(packet, filtered);
                        if (plugin.debug) {
                            plugin.getLogger().info("[debug] tab text=" + text + " orig=" + (original == null ? 0 : original.length)
                                    + " kept=" + filtered.length);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            super.write(ctx, msg, promise);
        }
    }

    // ---------------- 过滤逻辑 ----------------

    boolean isWhitelisted(String text) {
        String cmd = commandOf(text);
        if (cmd == null) {
            return false;
        }
        if (whitelist.contains(cmd)) {
            return true;
        }
        int idx = cmd.indexOf(':');
        return idx > 0 && whitelist.contains(cmd.substring(idx + 1));
    }

    static String commandOf(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        if (t.startsWith("/")) {
            t = t.substring(1);
        }
        if (t.isEmpty()) {
            return null;
        }
        int space = t.indexOf(' ');
        String cmd = space < 0 ? t : t.substring(0, space);
        return cmd.isEmpty() ? null : cmd.toLowerCase(Locale.ROOT);
    }

    String[] filterCompletions(String[] original) {
        if (original == null || original.length == 0) {
            return new String[0];
        }
        if (!keepPlayerNames) {
            return new String[0];
        }
        List<String> keep = new ArrayList<String>();
        for (String c : original) {
            if (c == null) {
                continue;
            }
            if (isOnlinePlayer(c)) {
                keep.add(c);
            }
        }
        return keep.toArray(new String[keep.size()]);
    }

    private boolean isOnlinePlayer(String name) {
        return name != null && onlineNames.contains(name.toLowerCase(Locale.ROOT));
    }

    // ---------------- 指令 ----------------

    class TabGuardCommand implements org.bukkit.command.CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!sender.hasPermission("tabguard.admin") && !sender.isOp()) {
                sender.sendMessage(color("&c你没有权限"));
                return true;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
                sender.sendMessage(color("&8&m--------------------------------"));
                sender.sendMessage(color("&6&lTabGuard &7Tab 补全保护"));
                sender.sendMessage(color("&e/tabguard help &7- 帮助"));
                sender.sendMessage(color("&e/tabguard list &7- 查看补全白名单"));
                sender.sendMessage(color("&e/tabguard add <指令> &7- 放行某条指令的补全"));
                sender.sendMessage(color("&e/tabguard remove <指令> &7- 移除白名单"));
                sender.sendMessage(color("&e/tabguard reload &7- 重载 config.yml"));
                sender.sendMessage(color("&7普通玩家只能补全“在线玩家名字”，其它补全全部清空"));
                sender.sendMessage(color("&7OP（tabguard.bypass）不受限制"));
                sender.sendMessage(color("&8&m--------------------------------"));
                return true;
            }
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("reload")) {
                loadConfig();
                sender.sendMessage(color("&a已重载，白名单 " + whitelist.size() + " 条"));
                return true;
            }
            if (sub.equals("list")) {
                sender.sendMessage(color("&e补全白名单: &f" + (whitelist.isEmpty() ? "（空）" : String.join(", ", whitelist))));
                return true;
            }
            if (sub.equals("add")) {
                if (args.length < 2) {
                    sender.sendMessage(color("&e用法: /tabguard add <指令>"));
                    return true;
                }
                String cmd = args[1].toLowerCase(Locale.ROOT).replace("/", "");
                whitelist.add(cmd);
                saveWhitelist();
                sender.sendMessage(color("&a已放行 &f/" + cmd + " &a的补全"));
                return true;
            }
            if (sub.equals("remove")) {
                if (args.length < 2) {
                    sender.sendMessage(color("&e用法: /tabguard remove <指令>"));
                    return true;
                }
                String cmd = args[1].toLowerCase(Locale.ROOT).replace("/", "");
                whitelist.remove(cmd);
                saveWhitelist();
                sender.sendMessage(color("&a已移除 &f/" + cmd));
                return true;
            }
            sender.sendMessage(color("&c未知子命令，/tabguard help"));
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            List<String> out = new ArrayList<String>();
            if (args.length == 1) {
                out.addAll(Arrays.asList("help", "list", "add", "remove", "reload"));
                return filter(out, args[0]);
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("add") || args[0].equalsIgnoreCase("remove"))) {
                out.addAll(whitelist);
                return filter(out, args[1]);
            }
            return out;
        }

        private List<String> filter(List<String> list, String prefix) {
            List<String> out = new ArrayList<String>();
            String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
            for (String s : list) {
                if (s.toLowerCase(Locale.ROOT).startsWith(p)) {
                    out.add(s);
                }
            }
            return out;
        }
    }

    private void saveWhitelist() {
        try {
            File f = new File(getDataFolder(), "config.yml");
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(new InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8));
            List<String> list = new ArrayList<String>(whitelist);
            Collections.sort(list);
            yaml.set("whitelist", list);
            yaml.save(f);
        } catch (Exception e) {
            getLogger().warning("保存 config.yml 失败: " + e.getMessage());
        }
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
