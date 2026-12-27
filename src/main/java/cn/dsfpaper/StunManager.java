package cn.dsfpaper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 玩家与全部生物的定身管理，以及堆叠 60+ 的长按大范围定身 */
public final class StunManager implements Listener {

    private static final class State {
        LivingEntity target;
        Player caster;
        Location lock;
        long until;
        double totalSeconds;
        BossBar bar; // 仅玩家
    }

    /** 长按蓄力：纯服务端用连续左键挥手包作为心跳 */
    private static final class Charge {
        long start;
        long last;
        int amount;
        Charge(long start, long last, int amount) {
            this.start = start; this.last = last; this.amount = amount;
        }
    }

    private final DsfPaperPlugin plugin;
    private final Map<UUID, State> states = new HashMap<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final Map<UUID, Charge> charges = new HashMap<>();

    StunManager(DsfPaperPlugin plugin) { this.plugin = plugin; }

    void start() {
        new BukkitRunnable() {
            @Override public void run() { tick(); }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    public boolean isStunned(Player p) { return states.containsKey(p.getUniqueId()); }
    public boolean isFrozen(LivingEntity e) { return states.containsKey(e.getUniqueId()); }

    /** 命中：玩家锁位置/交互/指令（仅视角与聊天可用），生物直接冻结 AI；重复命中时长叠加 */
    public void apply(LivingEntity target, Player caster, double seconds) {
        apply(target, caster, seconds, true);
    }

    /** 符咒命中：本体 + 2 格内其它生物一并被定（不递归连锁） */
    public void applyHit(LivingEntity target, Player caster, double seconds) {
        chainStun(target, caster, seconds);
        apply(target, caster, seconds, true);
    }

    private void chainStun(LivingEntity center, Player caster, double seconds) {
        Location loc = center.getLocation();
        for (org.bukkit.entity.Entity e : center.getNearbyEntities(2, 2, 2)) {
            if (!(e instanceof LivingEntity le) || e.equals(center) || e.equals(caster)) continue; // 使用者不会被自己符咒定住
            if (e.getLocation().distance(loc) > 2.0) continue;
            apply(le, caster, seconds, false);
        }
    }

    public void apply(LivingEntity target, Player caster, double seconds, boolean sound) {
        // 施法者永远不会被自己的符咒定住，但其它玩家照常被定
        if (caster != null && target.getUniqueId().equals(caster.getUniqueId())) return;
        UUID id = target.getUniqueId();
        State s = states.get(id);
        if (s != null) {
            // 命中两种符咒后定时叠加
            s.until += (long) (seconds * 1000.0);
            s.totalSeconds += seconds;
            if (sound) plugin.visuals().playHit(target.getLocation());
            plugin.visuals().startSphere(target, (int) ((s.until - System.currentTimeMillis()) / 50));
            plugin.visuals().updateTimer(target, s.until);
            if (target instanceof Player player) {
                player.sendMessage("§6定身时长叠加 +" + String.format("%.0f", seconds) + "s");
            }
            return;
        }
        s = new State();
        s.target = target;
        s.caster = caster;
        s.lock = target.getLocation().clone();
        s.until = System.currentTimeMillis() + (long) (seconds * 1000.0);
        s.totalSeconds = seconds;
        states.put(id, s);
        if (sound) plugin.visuals().playHit(target.getLocation());
        plugin.visuals().startSphere(target, (int) (seconds * 20));
        plugin.visuals().startTimer(target, s.until);
        if (target instanceof Player player) {
            s.bar = Bukkit.createBossBar("§6定", BarColor.YELLOW, BarStyle.SOLID);
            s.bar.addPlayer(player);
            setGravity(player, false);
            player.sendMessage("§6你被定身符咒锁住了！只能转动视角，可以聊天。");
            player.sendActionBar(Component.text("定").color(NamedTextColor.GOLD));
        } else {
            setMobAi(target, false); // 不移动、不攻击、不寻路
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        Iterator<State> it = states.values().iterator();
        while (it.hasNext()) {
            State s = it.next();
            if (!s.target.isValid() || now >= s.until) {
                release(s);
                it.remove();
                continue;
            }
            double left = (s.until - now) / 1000.0;
            if (s.target instanceof Player player) {
                if (!player.isOnline()) { release(s, true); it.remove(); continue; }
                double progress = Math.max(0.0, Math.min(1.0, left / Math.max(0.1, s.totalSeconds)));
                s.bar.setProgress(progress);
                s.bar.setTitle("§6定 §e" + String.format("%.1f", left) + "s");
                player.sendActionBar(Component.text("定 ").color(NamedTextColor.GOLD)
                        .append(Component.text(String.format("%.1fs", left)).color(NamedTextColor.YELLOW)));
                drawGoldBorder(player, now);
            } else {
                // 生物：持续压制 AI，并把外力造成的位移拉回锁点
                setMobAi(s.target, false);
                if (s.lock != null && s.target.getLocation().distanceSquared(s.lock) > 0.01) {
                    s.target.teleport(s.lock);
                }
            }
        }
        // 蓄力超时清理（松开左键后不再收到挥手包）
        Iterator<Map.Entry<UUID, Charge>> ci = charges.entrySet().iterator();
        while (ci.hasNext()) {
            if (now - ci.next().getValue().last > 1000) ci.remove();
        }
    }

    /** 动态金色边框：沿玩家视野四周循环移动的金色粒子 */
    private void drawGoldBorder(Player p, long now) {
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0)).normalize();
        Vector up = right.clone().crossProduct(dir).normalize();
        Vector base = eye.toVector().add(dir.clone().multiply(2.0));
        double t = (now / 45.0) % 4.0;
        double x, y;
        if (t < 1) { x = -1.0 + 2.0 * t; y = -0.55; }
        else if (t < 2) { x = 1.0; y = -0.55 + 1.1 * (t - 1); }
        else if (t < 3) { x = 1.0 - 2.0 * (t - 2); y = 0.55; }
        else { x = -1.0; y = 0.55 - 1.1 * (t - 3); }
        Location point = base.clone().add(right.multiply(x)).add(up.multiply(y))
                .toLocation(p.getWorld());
        p.spawnParticle(Particle.DUST, point, 1, 0, 0, 0, 0,
                new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.2f));
    }

    private void release(State s) { release(s, true); }

    private void release(State s, boolean doExplode) {
        if (s.bar != null) s.bar.removeAll();
        if (s.target instanceof Player player) {
            setGravity(player, true);
            player.sendActionBar(Component.empty());
            player.sendMessage("§7定身结束");
        } else {
            setMobAi(s.target, true);
        }
        plugin.visuals().stopSphere(s.target);
        plugin.visuals().stopTimer(s.target);
        if (doExplode) explode(s.target);
    }

    /** 定身结束：半径 1 格爆开伤害，玩家 2 / 中立或普通动物 4 / 怪物 16 */
    private void explode(LivingEntity center) {
        Location l = center.getLocation();
        List<LivingEntity> affected = new ArrayList<>();
        for (org.bukkit.entity.Entity e : center.getNearbyEntities(1, 1, 1)) {
            if (!(e instanceof LivingEntity le)) continue;
            if (e.getLocation().distance(l) > 1.0) continue;
            affected.add(le);
        }
        damageByKind(center);
        for (LivingEntity le : affected) damageByKind(le);
        // 死亡则符咒散开，没死才用现在的爆点特效
        if (center.isDead() || !center.isValid()) plugin.visuals().scatterTalismans(l);
        else plugin.visuals().playExplode(l);
        for (LivingEntity le : affected) {
            if (le.isDead() || !le.isValid()) plugin.visuals().scatterTalismans(le.getLocation());
        }
    }

    private void damageByKind(LivingEntity le) {
        double dmg;
        if (le instanceof Player) dmg = 2.0;
        else if (le instanceof org.bukkit.entity.Monster) dmg = 16.0;
        else dmg = 4.0;
        le.damage(dmg);
    }

    void releaseAll() {
        for (State s : states.values()) release(s, false);
        states.clear();
    }

    private static void setGravity(Player p, boolean gravity) {
        try {
            Method m = p.getClass().getMethod("setGravity", boolean.class);
            m.invoke(p, gravity);
        } catch (Throwable ignored) { }
    }

    /** Bukkit Mob#setAI，反射兜底避免版本差异 */
    private static void setMobAi(LivingEntity entity, boolean ai) {
        if (!(entity instanceof Mob)) return;
        try {
            Method m = entity.getClass().getMethod("setAI", boolean.class);
            m.invoke(entity, ai);
        } catch (Throwable ignored) { }
    }

    private void cancelIf(Player p, Cancellable e) {
        if (isStunned(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(PlayerMoveEvent e) {
        State s = states.get(e.getPlayer().getUniqueId());
        if (s == null) return;
        Location to = e.getTo();
        if (to == null) return;
        Location keep = s.lock.clone();
        keep.setYaw(to.getYaw());
        keep.setPitch(to.getPitch());
        e.setTo(keep); // 位置不动，只保留视角变化；可停在半空
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerTeleport(PlayerTeleportEvent e) {
        if (!isStunned(e.getPlayer())) return;
        // 被定前扔出的末影珍珠落地、传送命令等都不改变位置
        switch (e.getCause()) {
            case ENDER_PEARL, COMMAND, PLUGIN -> e.setCancelled(true);
            default -> { }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityTeleport(EntityTeleportEvent e) {
        if (e.getEntity() instanceof LivingEntity le && isFrozen(le)) e.setCancelled(true);
    }

    /** 被定生物不能攻击、不能选中目标 */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamageByEntity(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof LivingEntity le && isFrozen(le)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTarget(EntityTargetEvent e) {
        if (e.getEntity() instanceof LivingEntity le && isFrozen(le)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (isStunned(e.getPlayer())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("§c定身期间不可使用任何指令（聊天不受影响）");
        }
    }

    @EventHandler public void onInteractEntity(PlayerInteractEntityEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onAnimation(PlayerAnimationEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onSneak(PlayerToggleSneakEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onSprint(PlayerToggleSprintEvent e) { cancelIf(e.getPlayer(), e); }
    @EventHandler public void onHeld(PlayerItemHeldEvent e) { cancelIf(e.getPlayer(), e); }

    /** 普通符咒左键：短按单发（60+ 堆叠同样可用），60+ 持续按住 2 秒则另触发大招 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.LEFT_CLICK_AIR && e.getAction() != Action.LEFT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!plugin.items().isStun(item)) return;
        e.setCancelled(true);
        if (isStunned(p)) return;

        long now = System.currentTimeMillis();
        int amount = item.getAmount();
        if (amount >= 60) {
            // 长按 2 秒：连续左键挥手包作为心跳；短按则延迟判定为单发
            Charge c = charges.get(p.getUniqueId());
            if (c == null || c.amount != amount || now - c.last > 900) {
                c = new Charge(now, now, amount);
                charges.put(p.getUniqueId(), c);
                final Charge ref = c;
                new BukkitRunnable() {
                    @Override public void run() {
                        Charge cur = charges.get(p.getUniqueId());
                        if (cur != ref) return; // 已被大招 / mod 信号消费
                        if (System.currentTimeMillis() - cur.last < 250) return; // 仍在按住
                        charges.remove(p.getUniqueId());
                        fireSingle(p); // 短按：60+ 也能左键单发
                    }
                }.runTaskLater(plugin, 6L);
            } else {
                c.last = now;
            }
            if (now - c.start >= 2000) {
                charges.remove(p.getUniqueId());
                burst(p, amount);
            }
            return;
        }
        charges.remove(p.getUniqueId());
        fireSingle(p);
    }

    /** 单发：任意堆叠数都可用，只消耗 1 张，进入 10 秒冷却 */
    private void fireSingle(Player p) {
        long now = System.currentTimeMillis();
        boolean freeCd = plugin.noCooldown(p);
        boolean freeUse = plugin.noConsume(p);
        Long cd = cooldown.get(p.getUniqueId());
        if (!freeCd && cd != null && now < cd) {
            p.sendActionBar(Component.text(
                    "符咒冷却 " + String.format("%.1fs", (cd - now) / 1000.0))
                    .color(NamedTextColor.GRAY));
            return;
        }
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!plugin.items().isStun(item) || item.getAmount() <= 0) return;

        if (!freeUse) DsfPaperPlugin.consumeOne(p, item);
        if (!freeCd) {
            cooldown.put(p.getUniqueId(), now + plugin.stunCooldown() * 1000L);
            p.setCooldown(Material.ENDER_PEARL, plugin.stunCooldown() * 20); // 末影珍珠冷却读条
        }

        LivingEntity target = plugin.findAimedEntity(p, plugin.range(), true);
        Location dest = target != null ? target.getEyeLocation() : plugin.rayEnd(p,
                Math.min(plugin.range(), plugin.stripSpeed())); // 未命中时飞 1 秒后散去
        plugin.visuals().launchStrips(p, dest, () -> {
            if (target != null && target.isValid()) applyHit(target, p, plugin.stunSeconds());
        });
    }

    /** 瞬时大范围定身：半径 35 格，60-63 按堆叠数量定住，64 全定；消耗整组 */
    private void burst(Player p, int amount) {
        long now = System.currentTimeMillis();
        // 大招与单发并存：即使刚短按过单发进入冷却，长按满 2 秒仍可放大招
        boolean freeCd = plugin.noCooldown(p);
        boolean freeUse = plugin.noConsume(p);
        if (!freeUse) DsfPaperPlugin.consumeStack(p);
        if (!freeCd) {
            cooldown.put(p.getUniqueId(), now + plugin.stunCooldown() * 1000L);
            p.setCooldown(Material.ENDER_PEARL, plugin.stunCooldown() * 20);
        }
        plugin.visuals().playCast(p);
        plugin.visuals().playHit(p.getLocation());

        double r = plugin.burstRadius();
        Location center = p.getLocation();
        List<LivingEntity> candidates = new ArrayList<>();
        for (org.bukkit.entity.Entity e : p.getNearbyEntities(r, r, r)) {
            if (!(e instanceof LivingEntity le) || e.equals(p)) continue;
            if (e.getLocation().distance(center) > r) continue;
            if (isFrozen(le)) continue;
            candidates.add(le);
        }
        candidates.sort(Comparator.comparingDouble(le -> le.getLocation().distance(center)));
        int limit = amount >= 64 ? candidates.size() : amount;
        int n = 0;
        for (LivingEntity le : candidates) {
            if (n >= limit) break;
            apply(le, p, plugin.stunSeconds(), false);
            n++;
        }
        p.sendMessage("§6大范围定身：半径 " + (int) r + " 格内定住 " + n + " 个生物（消耗一整组）");
        p.sendActionBar(Component.text("定 × " + n).color(NamedTextColor.GOLD));
    }

    /** 客户端 mod 左键短按发来的单发信号（60+ 堆叠也能单发） */
    void clientFire(Player p) {
        if (isStunned(p)) return;
        charges.remove(p.getUniqueId()); // 取消短按延迟判定与蓄力，避免重复触发
        fireSingle(p);
    }

    /** 客户端 mod 长按 2 秒后发来的大招信号（联机精确触发，不依赖挥手包近似） */
    void clientBurst(Player p) {
        if (isStunned(p)) return;
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!plugin.items().isStun(item)) return;
        int amount = item.getAmount();
        if (amount < 60) return;
        charges.remove(p.getUniqueId());
        burst(p, amount);
    }
}
