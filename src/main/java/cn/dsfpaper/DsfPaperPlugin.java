package cn.dsfpaper;

import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

public final class DsfPaperPlugin extends JavaPlugin {

    private NamespacedKey typeKey;
    private TalismanItems items;
    private Recipes recipes;
    private Visuals visuals;
    private StunManager stun;
    private TrackingManager tracking;

    private double range;
    private double stripSpeed;
    private double stunSeconds;
    private double trackStunSeconds;
    private int stunCooldown;
    private int trackCooldown;
    private double burstRadius;
    private final java.util.Set<java.util.UUID> debugPlayers = new java.util.HashSet<>();

    /** 调试模式：仅 OP 开启，生存模式下也不消耗物品、不进冷却 */
    public boolean debugEnabled(Player p) {
        return p != null && debugPlayers.contains(p.getUniqueId());
    }

    public boolean toggleDebug(Player p) {
        java.util.UUID id = p.getUniqueId();
        if (!debugPlayers.add(id)) { debugPlayers.remove(id); return false; }
        return true;
    }

    /** 创造模式或调试模式：使用不消耗物品；仅调试模式额外免除冷却 */
    public boolean noConsume(Player p) {
        return debugEnabled(p) || p.getGameMode() == org.bukkit.GameMode.CREATIVE;
    }

    public boolean noCooldown(Player p) { return debugEnabled(p); }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        typeKey = new NamespacedKey(this, "talisman_type");
        range = getConfig().getDouble("range", 150.0);
        stripSpeed = getConfig().getDouble("strip-speed", 30.0);
        stunSeconds = getConfig().getDouble("stun-seconds", 7.0);
        trackStunSeconds = getConfig().getDouble("track-stun-seconds", 10.0);
        stunCooldown = getConfig().getInt("stun-cooldown-seconds", 10);
        trackCooldown = getConfig().getInt("track-cooldown-seconds", 15);
        burstRadius = getConfig().getDouble("burst-radius", 35.0);

        items = new TalismanItems(this);
        recipes = new Recipes(this);
        visuals = new Visuals(this);
        stun = new StunManager(this);
        tracking = new TrackingManager(this);

        recipes.register();
        getServer().getPluginManager().registerEvents(stun, this);
        getServer().getPluginManager().registerEvents(tracking, this);

        // 客户端 Mod 可发送此通道实现真正的 V 键切换
        getServer().getMessenger().registerIncomingPluginChannel(
                this, "dsfpaper:track",
                (channel, player, message) -> tracking.toggle(player));
        // 客户端 mod 左键短按发此信号：60+ 堆叠也能单发（联机精确触发）
        getServer().getMessenger().registerIncomingPluginChannel(
                this, "dsfpaper:fire",
                (channel, player, message) -> stun.clientFire(player));
        // 客户端 mod 长按 2 秒后发此信号，避免联机时只靠挥手包近似
        getServer().getMessenger().registerIncomingPluginChannel(
                this, "dsfpaper:burst",
                (channel, player, message) -> stun.clientBurst(player));

        visuals.start();
        stun.start();
        tracking.start();
        getLogger().info("DsfPaper 已启用：定身符咒 / 追踪·定身符咒");
    }

    @Override
    public void onDisable() {
        if (visuals != null) visuals.cleanup();
        if (stun != null) stun.releaseAll();
        getLogger().info("DsfPaper 已卸载");
    }

    public NamespacedKey typeKey() { return typeKey; }
    public TalismanItems items() { return items; }
    public Visuals visuals() { return visuals; }
    public StunManager stun() { return stun; }
    public TrackingManager tracking() { return tracking; }
    public double range() { return range; }
    public double stripSpeed() { return stripSpeed; }
    public double stunSeconds() { return stunSeconds; }
    public double trackStunSeconds() { return trackStunSeconds; }
    public int stunCooldown() { return stunCooldown; }
    public int trackCooldown() { return trackCooldown; }
    public double burstRadius() { return burstRadius; }

    /** 消耗主手一张符咒（无论是否命中都会调用） */
    public static void consumeOne(Player player, ItemStack item) {
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() != item.getType()) return;
        if (hand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            hand.setAmount(hand.getAmount() - 1);
            player.getInventory().setItemInMainHand(hand);
        }
    }

    /** 大招：直接消耗主手一整组 */
    public static void consumeStack(Player player) {
        player.getInventory().setItemInMainHand(null);
    }

    /** 找出准星对准的任意生物（含玩家），可要求无方块遮挡 */
    public LivingEntity findAimedEntity(Player shooter, double maxDistance, boolean requireSight) {
        Location eye = shooter.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        LivingEntity best = null;
        double bestAngle = Double.MAX_VALUE;
        for (LivingEntity target : shooter.getWorld().getLivingEntities()) {
            if (target.equals(shooter)) continue;
            if (target instanceof Player tp && !tp.isOnline()) continue;
            // 只对生物放大判定箱约两倍（容错，不增加有效距离）
            Vector delta = target.getEyeLocation().toVector().subtract(eye.toVector());
            double dist = delta.length();
            if (dist > maxDistance || dist < 0.001) continue;
            double dot = dir.dot(delta.clone().normalize());
            if (dot < 0.90) continue;
            org.bukkit.util.BoundingBox box = target.getBoundingBox().clone();
            if (!(target instanceof Player)) {
                box.expand(box.getWidthX() * 0.5, box.getHeight() * 0.5, box.getWidthZ() * 0.5);
            }
            if (box.rayTrace(eye.toVector(), dir, maxDistance) == null) continue;
            if (requireSight && blockedBefore(eye, dir, dist, maxDistance)) continue;
            double angle = Math.acos(Math.min(1.0, Math.max(-1.0, dot)));
            if (angle < bestAngle) { bestAngle = angle; best = target; }
        }
        return best;
    }

    /** 找出准星对准的玩家，可要求无方块遮挡 */
    public Player findAimedPlayer(Player shooter, double maxDistance, boolean requireSight) {
        Location eye = shooter.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Player best = null;
        double bestAngle = Double.MAX_VALUE;
        for (Player target : shooter.getWorld().getPlayers()) {
            if (target.equals(shooter) || !target.isOnline()) continue;
            Vector delta = target.getEyeLocation().toVector().subtract(eye.toVector());
            double dist = delta.length();
            if (dist > maxDistance || dist < 0.001) continue;
            double dot = dir.dot(delta.clone().normalize());
            if (dot < 0.98) continue;
            if (target.getBoundingBox().rayTrace(eye.toVector(), dir, maxDistance) == null) continue;
            if (requireSight && blockedBefore(eye, dir, dist, maxDistance)) continue;
            double angle = Math.acos(Math.min(1.0, Math.max(-1.0, dot)));
            if (angle < bestAngle) { bestAngle = angle; best = target; }
        }
        return best;
    }

    /** 视线是否被方块提前挡住 */
    public boolean blockedBefore(Location eye, Vector dir, double distance, double maxDistance) {
        RayTraceResult hit = eye.getWorld().rayTraceBlocks(eye, dir, maxDistance,
                FluidCollisionMode.NEVER, true);
        if (hit == null) return false;
        return hit.getHitPosition().distance(eye.toVector()) < distance - 0.8;
    }

    /** 准星射线终点（命中方块或最远距离） */
    public Location rayEnd(Player player, double maxDistance) {
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        RayTraceResult hit = eye.getWorld().rayTraceBlocks(eye, dir, maxDistance,
                FluidCollisionMode.NEVER, true);
        if (hit != null) return hit.getHitPosition().toLocation(eye.getWorld());
        return eye.toVector().add(dir.multiply(maxDistance)).toLocation(eye.getWorld());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("ds")) {
            if (args.length == 0 || !args[0].equalsIgnoreCase("debug")) {
                sender.sendMessage("§c用法: /ds debug（仅 OP）");
                return true;
            }
            return debugCommand(sender);
        }
        if (!command.getName().equalsIgnoreCase("dsf")) return false;
        if (args.length > 0 && args[0].equalsIgnoreCase("debug")) return debugCommand(sender);
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage("§6===== DsfPaper 定身符咒 =====");
            sender.sendMessage("§e/dsf track §7切换追踪指标（客户端 mod 按 V 或命令）");
            sender.sendMessage("§e/dsf give <stun|track> [数量] §7发放符咒");
            sender.sendMessage("§e/ds debug §7切换调试模式（仅 OP，生存免消耗免冷却）");
            return true;
        }
        if (args[0].equalsIgnoreCase("track")) {
            if (!(sender instanceof Player)) { sender.sendMessage("§c仅玩家可用"); return true; }
            tracking.toggle((Player) sender);
            return true;
        }
        if (args[0].equalsIgnoreCase("give")) {
            if (!(sender instanceof Player)) { sender.sendMessage("§c仅玩家可用"); return true; }
            if (!sender.hasPermission("dsf.give")) { sender.sendMessage("§c没有权限"); return true; }
            Player p = (Player) sender;
            int amount = 1;
            if (args.length > 2) {
                try { amount = Integer.parseInt(args[2]); } catch (NumberFormatException ignored) { }
            }
            amount = Math.max(1, Math.min(64, amount));
            ItemStack give = args.length > 1 && args[1].equalsIgnoreCase("track")
                    ? items.createTrack() : items.createStun();
            give.setAmount(amount);
            p.getInventory().addItem(give);
            p.sendMessage("§6已发放 " + amount + " 张符咒");
            return true;
        }
        sender.sendMessage("§c未知子命令，使用 /dsf help");
        return true;
    }

    private boolean debugCommand(CommandSender sender) {
        if (!(sender instanceof Player)) { sender.sendMessage("§c仅玩家可用"); return true; }
        if (!sender.isOp() && !sender.hasPermission("dsf.debug")) {
            sender.sendMessage("§c仅 OP 可用");
            return true;
        }
        Player p = (Player) sender;
        boolean on = toggleDebug(p);
        p.sendMessage(on
                ? "§6调试模式已开启：生存模式下使用符咒不消耗物品、不进入冷却"
                : "§7调试模式已关闭");
        return true;
    }
}
