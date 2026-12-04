package dev.rage;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * RagePlugin: меню /rage со 100 читами. Открывается ТОЛЬКО у операторов (OP).
 * Проверка OP делается при открытии, при каждом клике и каждые 5 тиков (при снятии OP всё отключается).
 */
public final class RagePlugin extends JavaPlugin implements Listener, CommandExecutor {

    // ------------------------------------------------------------------ модель

    record Feature(String id, String name, Material icon, String desc, boolean toggle,
                   Consumer<Player> on, Consumer<Player> off, Consumer<Player> tick, boolean close) {}

    static final class Menu implements InventoryHolder {
        final int page;
        Inventory inv;
        Menu(int page) { this.page = page; }
        @Override public Inventory getInventory() { return inv; }
    }

    private static final int PER_PAGE = 45;

    private final List<Feature> features = new ArrayList<>();
    private final Map<String, Feature> byId = new HashMap<>();
    private final Map<UUID, Set<String>> active = new HashMap<>();
    private final Set<UUID> vanished = new HashSet<>();
    private NamespacedKey idKey;
    private NamespacedKey megaKey;
    private boolean inThorns = false;
    private boolean inVein = false;
    private final Map<UUID, Set<Location>> fakeBlocks = new HashMap<>();
    private final Map<UUID, Location> safeLoc = new HashMap<>();
    private final Map<UUID, Location> freecamLoc = new HashMap<>();
    private final Map<UUID, GameMode> freecamMode = new HashMap<>();
    private final Map<UUID, Set<UUID>> espGlowed = new HashMap<>();
    private int tickCount = 0;

    // ------------------------------------------------------------------ жизненный цикл

    @Override
    public void onEnable() {
        idKey = new NamespacedKey(this, "feature");
        megaKey = new NamespacedKey(this, "megamace");
        registerFeatures();
        registerMeteorFeatures();
        if (getCommand("rage") != null) getCommand("rage").setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::tickAll, 5L, 5L);
        getLogger().info("Загружено функций: " + features.size());
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) disableAll(p);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Команда только для игроков.");
            return true;
        }
        if (!p.isOp()) {
            p.sendMessage(t("Нет доступа: нужны права оператора (OP).", NamedTextColor.RED));
            return true;
        }
        open(p, 0);
        return true;
    }

    // ------------------------------------------------------------------ меню

    private static Component t(String s, NamedTextColor col) {
        return Component.text(s, col).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack named(Material m, String name, NamedTextColor col) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(t(name, col));
        it.setItemMeta(meta);
        return it;
    }

    private void open(Player p, int page) {
        int pages = (features.size() + PER_PAGE - 1) / PER_PAGE;
        page = Math.max(0, Math.min(page, pages - 1));
        Menu m = new Menu(page);
        Inventory inv = Bukkit.createInventory(m, 54,
                Component.text("RAGE MENU  " + (page + 1) + "/" + pages, NamedTextColor.DARK_RED, TextDecoration.BOLD));
        m.inv = inv;

        for (int i = 0; i < PER_PAGE; i++) {
            int idx = page * PER_PAGE + i;
            if (idx >= features.size()) break;
            inv.setItem(i, icon(p, features.get(idx)));
        }
        ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY);
        for (int s = 45; s < 54; s++) inv.setItem(s, filler);
        if (page > 0) inv.setItem(45, named(Material.ARROW, "← Назад", NamedTextColor.YELLOW));
        inv.setItem(47, named(Material.REDSTONE_BLOCK, "Выключить все читы", NamedTextColor.RED));
        inv.setItem(49, named(Material.BARRIER, "Закрыть", NamedTextColor.RED));
        if (page < pages - 1) inv.setItem(53, named(Material.ARROW, "Вперёд →", NamedTextColor.YELLOW));
        p.openInventory(inv);
    }

    private ItemStack icon(Player p, Feature f) {
        boolean on = f.toggle() && isOn(p, f.id());
        ItemStack it = new ItemStack(f.icon());
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text(f.name(), on ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(t(f.desc(), NamedTextColor.GRAY));
        lore.add(Component.empty());
        if (f.toggle()) {
            lore.add(on ? t("● ВКЛЮЧЕНО", NamedTextColor.GREEN) : t("○ выключено", NamedTextColor.DARK_GRAY));
        } else {
            lore.add(t("▶ Нажми, чтобы применить", NamedTextColor.YELLOW));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, f.id());
        if (on) meta.setEnchantmentGlintOverride(true);
        it.setItemMeta(meta);
        return it;
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu m)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (!p.isOp()) { p.closeInventory(); return; }
        if (e.getClickedInventory() != e.getInventory()) return;

        int slot = e.getRawSlot();
        if (slot == 45 && m.page > 0) { open(p, m.page - 1); return; }
        if (slot == 53) { open(p, m.page + 1); return; }
        if (slot == 49) { p.closeInventory(); return; }
        if (slot == 47) { disableAll(p); open(p, m.page); return; }

        ItemStack it = e.getCurrentItem();
        if (it == null || !it.hasItemMeta()) return;
        String id = it.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
        if (id == null) return;
        Feature f = byId.get(id);
        if (f == null) return;

        try {
            if (f.toggle()) {
                flip(p, f);
                e.getInventory().setItem(slot, icon(p, f));
                p.sendActionBar(Component.text(f.name() + (isOn(p, f.id()) ? " — ВКЛ" : " — ВЫКЛ"),
                        isOn(p, f.id()) ? NamedTextColor.GREEN : NamedTextColor.RED));
            } else {
                if (f.close()) p.closeInventory();
                f.on().accept(p);
                p.sendActionBar(Component.text(f.name() + " ✔", NamedTextColor.GOLD));
            }
        } catch (Exception ex) {
            p.sendMessage(t("Ошибка: " + ex.getMessage(), NamedTextColor.RED));
            getLogger().warning("Feature " + id + " failed: " + ex);
        }
    }

    // ------------------------------------------------------------------ состояние / тики

    private boolean isOn(Player p, String id) {
        Set<String> s = active.get(p.getUniqueId());
        return s != null && s.contains(id);
    }

    private void flip(Player p, Feature f) {
        Set<String> set = active.computeIfAbsent(p.getUniqueId(), k -> new HashSet<>());
        if (set.remove(f.id())) {
            if (f.off() != null) f.off().accept(p);
        } else {
            set.add(f.id());
            if (f.on() != null) f.on().accept(p);
        }
    }

    private void disableAll(Player p) {
        Set<String> set = active.remove(p.getUniqueId());
        if (set == null) return;
        for (String id : set) {
            Feature f = byId.get(id);
            if (f != null && f.off() != null) {
                try { f.off().accept(p); } catch (Exception ignored) { }
            }
        }
    }

    private void tickAll() {
        tickCount += 5;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Set<String> set = active.get(p.getUniqueId());
            if (set == null || set.isEmpty()) continue;
            if (!p.isOp()) { disableAll(p); continue; } // сняли OP — читы выключаются
            for (String id : new ArrayList<>(set)) {
                Feature f = byId.get(id);
                if (f != null && f.tick() != null) {
                    try { f.tick().accept(p); } catch (Exception ignored) { }
                }
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        disableAll(e.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        for (UUID id : vanished) {
            Player v = Bukkit.getPlayer(id);
            if (v != null) e.getPlayer().hidePlayer(this, v);
        }
    }

    // ------------------------------------------------------------------ события читов

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        if (isOn(p, "god")) { e.setCancelled(true); return; }
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL && isOn(p, "nofall")) e.setCancelled(true);
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && isOn(p, "nohunger")) {
            e.setCancelled(true);
            p.setFoodLevel(20);
            p.setSaturation(20f);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        // шипы: бьют обидчика в ответ
        if (!inThorns && e.getEntity() instanceof Player victimPlayer && isOn(victimPlayer, "thorns")
                && e.getDamager() instanceof LivingEntity attacker && attacker != victimPlayer) {
            inThorns = true;
            try {
                attacker.damage(Math.max(6.0, e.getDamage() * 2), victimPlayer);
            } finally {
                inThorns = false;
            }
        }

        Player atk = null;
        if (e.getDamager() instanceof Player direct) atk = direct;
        else if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player shooter) atk = shooter;
        if (atk == null || !atk.isOp() || !(e.getEntity() instanceof LivingEntity v)) return;

        // Мега-булава: убивает с 1 удара + золото-белые эффекты
        if (e.getDamager() == atk && isMegaMace(atk.getInventory().getItemInMainHand())) {
            e.setDamage(100000);
            megaFx(v.getLocation().add(0, v.getHeight() / 2, 0));
        }
        if (e.getDamager() == atk && isOn(atk, "crits") && atk.getFallDistance() <= 0f) {
            e.setDamage(e.getDamage() * 1.5);
            v.getWorld().spawnParticle(Particle.CRIT, v.getLocation().add(0, 1, 0), 15, 0.3, 0.4, 0.3, 0.2);
        }
        if (isOn(atk, "onehit")) e.setDamage(100000);
        if (isOn(atk, "lightninghit")) v.getWorld().strikeLightning(v.getLocation());
        if (isOn(atk, "firehit")) v.setFireTicks(200);
        if (isOn(atk, "freezehit")) v.setFreezeTicks(400);
        if (isOn(atk, "poisonhit")) v.addPotionEffect(new PotionEffect(PotionEffectType.POISON, 200, 2));
        if (isOn(atk, "witherhit")) v.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 200, 2));
        if (isOn(atk, "launchhit")) v.setVelocity(new Vector(0, 2, 0));
        if (isOn(atk, "vampire")) {
            AttributeInstance max = atk.getAttribute(Attribute.MAX_HEALTH);
            if (max != null) atk.setHealth(Math.min(max.getValue(), atk.getHealth() + 4));
        }
        if (isOn(atk, "explosivehit")) v.getWorld().createExplosion(v.getLocation(), 2.5f, false, false, atk);
        if (isOn(atk, "knockbackhit")) {
            Vector dir = atk.getLocation().getDirection();
            dir.setY(0);
            if (dir.lengthSquared() > 0.0001) {
                dir.normalize().multiply(3).setY(0.6);
                v.setVelocity(dir);
            }
        }
    }

    @EventHandler
    public void onBlockDamage(BlockDamageEvent e) {
        Player p = e.getPlayer();
        if (isOn(p, "autotool")) {
            PlayerInventory inv = p.getInventory();
            Block b = e.getBlock();
            int best = inv.getHeldItemSlot();
            float bestSpeed = b.getDestroySpeed(inv.getItemInMainHand());
            for (int i = 0; i < 9; i++) {
                ItemStack it = inv.getItem(i);
                float sp = b.getDestroySpeed(it == null ? new ItemStack(Material.AIR) : it);
                if (sp > bestSpeed) { bestSpeed = sp; best = i; }
            }
            inv.setHeldItemSlot(best);
        }
        if (isOn(p, "instamine")) e.setInstaBreak(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (!isOn(p, "autopickup") || p.getGameMode() == GameMode.CREATIVE) return;
        e.setDropItems(false);
        boolean dbl = isOn(p, "doubledrops");
        for (ItemStack d : e.getBlock().getDrops(p.getInventory().getItemInMainHand(), p)) {
            give(p, d);
            if (dbl) give(p, d.clone());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(BlockDropItemEvent e) {
        if (!isOn(e.getPlayer(), "doubledrops")) return;
        for (Item item : e.getItems()) {
            ItemStack s = item.getItemStack();
            s.setAmount(Math.min(s.getMaxStackSize(), s.getAmount() * 2));
            item.setItemStack(s);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isOp()) return;
        Material m = p.getInventory().getItemInMainHand().getType();
        Location eye = p.getEyeLocation();
        World w = p.getWorld();
        ThreadLocalRandom r = ThreadLocalRandom.current();

        if (m == Material.BLAZE_ROD && isOn(p, "fireballwand")) {
            e.setCancelled(true);
            LargeFireball f = p.launchProjectile(LargeFireball.class);
            f.setDirection(eye.getDirection());
            f.setYield(3f);
            f.setIsIncendiary(false);
        } else if (m == Material.STICK && isOn(p, "lightningwand")) {
            e.setCancelled(true);
            w.strikeLightning(lookTarget(p, 120));
        } else if (m == Material.GUNPOWDER && isOn(p, "tntcannon")) {
            e.setCancelled(true);
            Vector dir = eye.getDirection();
            w.spawn(eye.clone().add(dir), TNTPrimed.class, tnt -> {
                tnt.setFuseTicks(40);
                tnt.setVelocity(dir.clone().multiply(2));
            });
        } else if (m == Material.FEATHER && isOn(p, "arrowrain")) {
            e.setCancelled(true);
            Location t = lookTarget(p, 100);
            for (int i = 0; i < 25; i++) {
                Location at = t.clone().add(r.nextDouble(-4, 4), 25, r.nextDouble(-4, 4));
                w.spawn(at, Arrow.class, a -> {
                    a.setVelocity(new Vector(0, -3, 0));
                    a.setShooter(p);
                    a.setCritical(true);
                    a.setPickupStatus(AbstractArrow.PickupStatus.CREATIVE_ONLY);
                });
            }
        } else if (m == Material.NETHER_STAR && isOn(p, "witherskull")) {
            e.setCancelled(true);
            WitherSkull s = p.launchProjectile(WitherSkull.class);
            s.setDirection(eye.getDirection());
            s.setCharged(true);
        } else if (m == Material.FIRE_CHARGE && isOn(p, "meteorwand")) {
            e.setCancelled(true);
            Location t = lookTarget(p, 100);
            for (int i = 0; i < 6; i++) {
                Location at = t.clone().add(r.nextDouble(-8, 8), 40, r.nextDouble(-8, 8));
                w.spawn(at, LargeFireball.class, f -> {
                    f.setDirection(new Vector(0, -1, 0));
                    f.setYield(3f);
                    f.setShooter(p);
                });
            }
        } else if (m == Material.COMPASS && isOn(p, "clicktp")) {
            e.setCancelled(true);
            tpLook(p, 100);
        }
    }

    // ------------------------------------------------------------------ события функций из Meteor

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Set<String> set = active.get(p.getUniqueId());
        if (set == null || set.isEmpty() || !p.isOp()) return;
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null) return;
        boolean movedXZ = from.getX() != to.getX() || from.getZ() != to.getZ();

        if (set.contains("longjump") && movedXZ) {
            double dy = to.getY() - from.getY();
            if (dy > 0.41 && dy < 0.43) {
                Vector d = p.getLocation().getDirection();
                d.setY(0);
                if (d.lengthSquared() > 0.0001) {
                    d.normalize().multiply(1.4).setY(0.5);
                    p.setVelocity(d);
                }
            }
        }
        if (set.contains("spider") && !p.isSneaking()) {
            Vector d = p.getLocation().getDirection();
            d.setY(0);
            if (d.lengthSquared() > 0.0001) {
                d.normalize().multiply(0.7);
                Location ahead = p.getLocation().add(d);
                if (ahead.getBlock().getType().isSolid() || ahead.clone().add(0, 1, 0).getBlock().getType().isSolid()) {
                    Vector v = p.getVelocity();
                    v.setY(0.32);
                    p.setVelocity(v);
                }
            }
        }
        if (set.contains("fastclimb") && !p.isSneaking() && to.getPitch() < -15
                && Tag.CLIMBABLE.isTagged(p.getLocation().getBlock().getType())) {
            Vector v = p.getVelocity();
            v.setY(0.4);
            p.setVelocity(v);
        }
        if (set.contains("autojump") && movedXZ && p.isOnGround() && !p.isSneaking()) {
            Vector v = p.getVelocity();
            v.setY(0.42);
            p.setVelocity(v);
        }
        if (set.contains("jesus")) jesus(p);
        if (set.contains("scaffold") && !p.isSneaking()) {
            Block under = p.getLocation().add(0, -1, 0).getBlock();
            if (under.getType().isAir()) {
                ItemStack hand = p.getInventory().getItemInMainHand();
                Material hm = hand.getType();
                if (hm.isBlock() && hm.isSolid()) {
                    under.setType(hm);
                    if (p.getGameMode() != GameMode.CREATIVE) hand.setAmount(hand.getAmount() - 1);
                }
            }
        }
        if (set.contains("safewalk") && movedXZ && from.getY() == to.getY() && p.isOnGround()) {
            Block below = to.clone().add(0, -1, 0).getBlock();
            if (!below.getType().isSolid() && !below.isLiquid()
                    && !to.clone().add(0, -2, 0).getBlock().getType().isSolid()) {
                e.setCancelled(true);
            }
        }
    }

    @EventHandler
    public void onToggleFlight(PlayerToggleFlightEvent e) {
        Player p = e.getPlayer();
        if (!e.isFlying() || !isOn(p, "airjump") || isOn(p, "fly")) return;
        if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) return;
        e.setCancelled(true);
        p.setFlying(false);
        Vector v = p.getVelocity();
        v.setY(0.65);
        p.setVelocity(v);
        p.setFallDistance(0f);
        p.getWorld().spawnParticle(Particle.CLOUD, p.getLocation(), 10, 0.3, 0.05, 0.3, 0.02);
    }

    @EventHandler
    public void onRiptide(PlayerRiptideEvent e) {
        Player p = e.getPlayer();
        if (!isOn(p, "tridentboost")) return;
        Bukkit.getScheduler().runTask(this, () ->
                p.setVelocity(p.getLocation().getDirection().multiply(4)));
    }

    @EventHandler
    public void onLaunch(ProjectileLaunchEvent e) {
        if (!(e.getEntity() instanceof AbstractArrow arrow)) return;
        if (!(arrow.getShooter() instanceof Player sp) || !sp.isOp() || !isOn(sp, "homing")) return;
        new BukkitRunnable() {
            int age = 0;

            @Override
            public void run() {
                if (!arrow.isValid() || arrow.isInBlock() || age++ > 100) { cancel(); return; }
                LivingEntity best = null;
                double bestD = 400;
                for (Entity en : arrow.getNearbyEntities(20, 20, 20)) {
                    if (en instanceof LivingEntity le && !(en instanceof ArmorStand) && en != sp) {
                        double d = en.getLocation().distanceSquared(arrow.getLocation());
                        if (d < bestD) { bestD = d; best = le; }
                    }
                }
                if (best != null) {
                    Vector to = best.getEyeLocation().toVector().subtract(arrow.getLocation().toVector());
                    if (to.lengthSquared() > 0.01) {
                        double speed = Math.max(arrow.getVelocity().length(), 1.5);
                        arrow.setVelocity(to.normalize().multiply(speed));
                    }
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (!isOn(p, "autorespawn")) return;
        Bukkit.getScheduler().runTaskLater(this, () -> { if (p.isOnline() && p.isDead()) p.spigot().respawn(); }, 2L);
    }

    @EventHandler(ignoreCancelled = true)
    public void onVein(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (inVein || p.isSneaking() || !isOn(p, "veinminer")) return;
        Block origin = e.getBlock();
        Material type = origin.getType();
        if (!isVeinable(type)) return;

        Set<Block> seen = new HashSet<>();
        Deque<Block> queue = new ArrayDeque<>();
        List<Block> found = new ArrayList<>();
        queue.add(origin);
        seen.add(origin);
        while (!queue.isEmpty() && found.size() < 64) {
            Block cur = queue.poll();
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        Block n = cur.getRelative(dx, dy, dz);
                        if (n.getType() == type && seen.add(n)) {
                            queue.add(n);
                            found.add(n);
                        }
                    }
        }
        inVein = true;
        try {
            for (Block b : found) p.breakBlock(b);
        } finally {
            inVein = false;
        }
    }

    // ------------------------------------------------------------------ помощники для функций из Meteor

    private static final Set<Material> BAD_FOOD = Set.of(Material.ROTTEN_FLESH, Material.SPIDER_EYE,
            Material.POISONOUS_POTATO, Material.PUFFERFISH, Material.GOLDEN_APPLE, Material.ENCHANTED_GOLDEN_APPLE,
            Material.SUSPICIOUS_STEW, Material.CHORUS_FRUIT);

    private static final PotionEffectType[] DEBUFFS = {
            PotionEffectType.BLINDNESS, PotionEffectType.NAUSEA, PotionEffectType.SLOWNESS, PotionEffectType.WEAKNESS,
            PotionEffectType.POISON, PotionEffectType.WITHER, PotionEffectType.HUNGER, PotionEffectType.MINING_FATIGUE,
            PotionEffectType.LEVITATION, PotionEffectType.DARKNESS, PotionEffectType.UNLUCK};

    private void consumeOne(PlayerInventory inv, int slot) {
        ItemStack it = inv.getItem(slot);
        if (it == null) return;
        if (it.getAmount() <= 1) inv.setItem(slot, null);
        else it.setAmount(it.getAmount() - 1);
    }

    private boolean isVeinable(Material m) {
        return m.name().endsWith("_ORE") || m == Material.ANCIENT_DEBRIS || Tag.LOGS.isTagged(m);
    }

    private int armorTier(Material m) {
        String n = m.name();
        if (n.startsWith("NETHERITE_")) return 6;
        if (n.startsWith("DIAMOND_")) return 5;
        if (n.startsWith("IRON_")) return 4;
        if (n.startsWith("CHAINMAIL_")) return 3;
        if (n.startsWith("COPPER_") || n.startsWith("GOLDEN_") || n.startsWith("TURTLE_")) return 2;
        if (n.startsWith("LEATHER_")) return 1;
        return 0;
    }

    /** 0 ботинки, 1 поножи, 2 нагрудник, 3 шлем, -1 не броня. */
    private int armorSlot(Material m) {
        String n = m.name();
        if (n.endsWith("_BOOTS")) return 0;
        if (n.endsWith("_LEGGINGS")) return 1;
        if (n.endsWith("_CHESTPLATE")) return 2;
        if (n.endsWith("_HELMET")) return 3;
        return -1;
    }

    private void autoArmor(Player p) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null || it.getType().isAir()) continue;
            int s = armorSlot(it.getType());
            if (s < 0) continue;
            ItemStack cur = switch (s) {
                case 0 -> inv.getBoots();
                case 1 -> inv.getLeggings();
                case 2 -> inv.getChestplate();
                default -> inv.getHelmet();
            };
            int curTier = (cur == null || cur.getType().isAir()) ? -1 : armorTier(cur.getType());
            if (armorTier(it.getType()) <= curTier) continue;
            ItemStack piece = it.clone();
            ItemStack old = cur == null ? null : cur.clone();
            switch (s) {
                case 0 -> inv.setBoots(piece);
                case 1 -> inv.setLeggings(piece);
                case 2 -> inv.setChestplate(piece);
                default -> inv.setHelmet(piece);
            }
            inv.setItem(i, old);
        }
    }

    private void nuke(Player p) {
        int broken = 0;
        Location l = p.getLocation();
        World w = p.getWorld();
        for (int dx = -3; dx <= 3 && broken < 30; dx++)
            for (int dz = -3; dz <= 3 && broken < 30; dz++)
                for (int dy = 0; dy <= 3 && broken < 30; dy++) {
                    Block b = w.getBlockAt(l.getBlockX() + dx, l.getBlockY() + dy, l.getBlockZ() + dz);
                    Material m = b.getType();
                    if (m.isAir() || b.isLiquid() || m.getHardness() < 0) continue;
                    if (p.breakBlock(b)) broken++;
                }
    }

    private void jesus(Player p) {
        Set<Location> old = fakeBlocks.computeIfAbsent(p.getUniqueId(), k -> new HashSet<>());
        Set<Location> now = new HashSet<>();
        if (!p.isSneaking()) {
            Location l = p.getLocation();
            int y = l.getBlockY() - 1;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Block b = l.getWorld().getBlockAt(l.getBlockX() + dx, y, l.getBlockZ() + dz);
                    Material bt = b.getType();
                    if ((bt == Material.WATER || bt == Material.LAVA) && !b.getRelative(BlockFace.UP).isLiquid()) {
                        now.add(b.getLocation());
                        Material fake = bt == Material.WATER ? Material.LIGHT_BLUE_STAINED_GLASS : Material.OBSIDIAN;
                        p.sendBlockChange(b.getLocation(), fake.createBlockData());
                    }
                }
            }
        }
        for (Location o : old) {
            if (!now.contains(o)) p.sendBlockChange(o, o.getBlock().getBlockData());
        }
        old.clear();
        old.addAll(now);
    }

    private void restoreFakes(Player p) {
        Set<Location> old = fakeBlocks.remove(p.getUniqueId());
        if (old == null) return;
        for (Location o : old) p.sendBlockChange(o, o.getBlock().getBlockData());
    }

    private void tpLook(Player p, double range) {
        Location eye = p.getEyeLocation();
        RayTraceResult res = p.getWorld().rayTraceBlocks(eye, eye.getDirection(), range);
        Location dest;
        if (res != null && res.getHitBlockFace() != null) {
            dest = res.getHitPosition().toLocation(p.getWorld()).add(res.getHitBlockFace().getDirection().multiply(0.6));
        } else {
            dest = eye.clone().add(eye.getDirection().multiply(range));
        }
        dest.setYaw(p.getLocation().getYaw());
        dest.setPitch(p.getLocation().getPitch());
        p.teleport(dest);
    }

    // ------------------------------------------------------------------ Прикосновение Мидаса

    @EventHandler
    public void onMidas(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || !p.isOp() || !isOn(p, "midas")) return;
        if (!(e.getRightClicked() instanceof LivingEntity v) || v instanceof ArmorStand || v == p || v.isDead()) return;
        e.setCancelled(true);
        midasTouch(p, v);
    }

    /** Мгновенно убивает цель и ставит золотые блоки по размеру её хитбокса. */
    private void midasTouch(Player p, LivingEntity v) {
        World w = v.getWorld();
        BoundingBox bb = v.getBoundingBox().clone();
        Location center = bb.getCenter().toLocation(w);
        double halfW = bb.getWidthX() / 2, halfH = bb.getHeight() / 2, halfD = bb.getWidthZ() / 2;

        v.setHealth(0);

        // блоки, которых касается хитбокс (с маленьким допуском, чтобы не задеть соседние)
        int x0 = (int) Math.floor(bb.getMinX() + 1e-6), x1 = (int) Math.floor(bb.getMaxX() - 1e-6);
        int y0 = (int) Math.floor(bb.getMinY() + 1e-6), y1 = (int) Math.floor(bb.getMaxY() - 1e-6);
        int z0 = (int) Math.floor(bb.getMinZ() + 1e-6), z1 = (int) Math.floor(bb.getMaxZ() - 1e-6);
        BoundingBox self = p.getBoundingBox();
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++) {
                    Block b = w.getBlockAt(x, y, z);
                    if (!(b.isEmpty() || b.isLiquid() || b.isPassable())) continue; // твёрдые блоки не трогаем
                    if (self.overlaps(BoundingBox.of(b))) continue;                 // не замуровываем самого оператора
                    b.setType(Material.GOLD_BLOCK, false);
                }

        Particle.DustOptions gold = new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.6f);
        w.spawnParticle(Particle.DUST, center, 100, halfW + 0.3, halfH + 0.3, halfD + 0.3, 0, gold);
        w.spawnParticle(Particle.TOTEM_OF_UNDYING, center, 40, halfW, halfH, halfD, 0.3);
        w.spawnParticle(Particle.END_ROD, center, 25, halfW, halfH, halfD, 0.1);
        w.playSound(center, Sound.BLOCK_BELL_USE, 1.5f, 1.4f);
        w.playSound(center, Sound.ENTITY_PLAYER_LEVELUP, 1.2f, 0.6f);
    }

    // ------------------------------------------------------------------ утилиты

    private Location lookTarget(Player p, double range) {
        Location eye = p.getEyeLocation();
        RayTraceResult res = p.getWorld().rayTraceBlocks(eye, eye.getDirection(), range);
        if (res != null) return res.getHitPosition().toLocation(p.getWorld());
        return eye.clone().add(eye.getDirection().multiply(range));
    }

    private void give(Player p, ItemStack it) {
        p.getInventory().addItem(it).values()
                .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
    }

    private ItemStack gear(Material m, Object... enchants) {
        ItemStack it = new ItemStack(m);
        for (int i = 0; i + 1 < enchants.length; i += 2) {
            it.addUnsafeEnchantment((Enchantment) enchants[i], (Integer) enchants[i + 1]);
        }
        ItemMeta meta = it.getItemMeta();
        meta.setUnbreakable(true);
        it.setItemMeta(meta);
        return it;
    }

    private boolean isMegaMace(ItemStack it) {
        return it != null && it.getType() == Material.MACE && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(megaKey, PersistentDataType.BYTE);
    }

    private ItemStack megaMace() {
        ItemStack it = gear(Material.MACE, Enchantment.DENSITY, 10, Enchantment.BREACH, 4,
                Enchantment.WIND_BURST, 3, Enchantment.MENDING, 1);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text("✦ МЕГА-БУЛАВА ✦", NamedTextColor.GOLD, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                t("Убивает с одного удара.", NamedTextColor.WHITE),
                t("Золотой свет сокрушает всё.", NamedTextColor.GOLD)));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(megaKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        return it;
    }

    /** Золото-белый взрыв: ударная волна, спираль, столб света и звуки. */
    private void megaFx(Location center) {
        World w = center.getWorld();
        if (w == null) return;
        Particle.DustOptions gold = new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.6f);
        Particle.DustOptions white = new Particle.DustOptions(Color.WHITE, 1.6f);

        w.playSound(center, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1.5f, 1.0f);
        w.playSound(center, Sound.BLOCK_BEACON_ACTIVATE, 1.2f, 1.6f);
        w.playSound(center, Sound.ENTITY_PLAYER_LEVELUP, 1.2f, 0.7f);
        w.spawnParticle(Particle.TOTEM_OF_UNDYING, center, 90, 0.4, 0.8, 0.4, 0.5);
        w.spawnParticle(Particle.FIREWORK, center, 60, 0.3, 0.6, 0.3, 0.2);
        w.spawnParticle(Particle.END_ROD, center, 50, 0.3, 0.6, 0.3, 0.25);

        new BukkitRunnable() {
            int tick = 0;

            @Override
            public void run() {
                if (tick >= 20) { cancel(); return; }

                // расширяющееся кольцо ударной волны (золото/белый вперемешку)
                double radius = 0.5 + tick * 0.35;
                int points = 40;
                for (int i = 0; i < points; i++) {
                    double a = 2 * Math.PI * i / points;
                    Location l = center.clone().add(Math.cos(a) * radius, -0.3, Math.sin(a) * radius);
                    w.spawnParticle(Particle.DUST, l, 1, 0, 0, 0, 0, (i % 2 == 0) ? gold : white);
                }

                // двойная спираль вверх
                for (int k = 0; k < 2; k++) {
                    double a = tick * 0.6 + k * Math.PI;
                    Location l = center.clone().add(Math.cos(a) * 0.9, tick * 0.25, Math.sin(a) * 0.9);
                    w.spawnParticle(Particle.DUST, l, 2, 0.03, 0.03, 0.03, 0, k == 0 ? gold : white);
                    w.spawnParticle(Particle.END_ROD, l, 1, 0, 0, 0, 0);
                }

                // столб света
                Location col = center.clone().add(0, tick * 0.4, 0);
                w.spawnParticle(Particle.END_ROD, col, 2, 0.1, 0.1, 0.1, 0.01);
                if (tick % 4 == 0) w.spawnParticle(Particle.TOTEM_OF_UNDYING, col, 12, 0.3, 0.3, 0.3, 0.2);
                tick++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private List<LivingEntity> mobsAround(Player p, double r) {
        List<LivingEntity> out = new ArrayList<>();
        for (Entity en : p.getNearbyEntities(r, r, r)) {
            if (en instanceof LivingEntity le && !(en instanceof Player) && !(en instanceof ArmorStand)) out.add(le);
        }
        return out;
    }

    private void setAttr(Player p, Attribute a, double v) {
        AttributeInstance i = p.getAttribute(a);
        if (i != null) i.setBaseValue(v);
    }

    private void resetAttr(Player p, Attribute a) {
        AttributeInstance i = p.getAttribute(a);
        if (i != null) i.setBaseValue(i.getDefaultValue());
    }

    // ------------------------------------------------------------------ помощники регистрации

    private void add(Feature f) { features.add(f); byId.put(f.id(), f); }
    private void toggle(String id, String n, Material m, String d, Consumer<Player> on, Consumer<Player> off, Consumer<Player> tick) { add(new Feature(id, n, m, d, true, on, off, tick, false)); }
    private void flag(String id, String n, Material m, String d) { toggle(id, n, m, d, null, null, null); }
    private void action(String id, String n, Material m, String d, Consumer<Player> run) { add(new Feature(id, n, m, d, false, run, null, null, false)); }
    private void actionC(String id, String n, Material m, String d, Consumer<Player> run) { add(new Feature(id, n, m, d, false, run, null, null, true)); }
    private void potion(String id, String n, Material m, PotionEffectType t, int amp) { toggle(id, n, m, "Постоянный эффект, уровень " + (amp + 1), null, p -> p.removePotionEffect(t), p -> p.addPotionEffect(new PotionEffect(t, 60, amp, false, false, true))); }
    private void attr(String id, String n, Material m, Attribute a, double v, String d) { toggle(id, n, m, d, p -> setAttr(p, a, v), p -> resetAttr(p, a), null); }
    private void trail(String id, String n, Material m, Particle part) { toggle(id, n, m, "Следы из частиц за тобой", null, null, p -> p.getWorld().spawnParticle(part, p.getLocation().add(0, 0.1, 0), 8, 0.3, 0.1, 0.3, 0.01)); }

    // ------------------------------------------------------------------ 100 функций

    private void registerFeatures() {
        // ===== Эффекты (18) =====
        potion("speed", "Скорость V", Material.SUGAR, PotionEffectType.SPEED, 4);
        potion("jumpboost", "Прыгучесть V", Material.SLIME_BALL, PotionEffectType.JUMP_BOOST, 4);
        potion("strength", "Сила V", Material.BLAZE_POWDER, PotionEffectType.STRENGTH, 4);
        potion("haste", "Спешка V", Material.GOLDEN_PICKAXE, PotionEffectType.HASTE, 4);
        potion("regen", "Регенерация IV", Material.GHAST_TEAR, PotionEffectType.REGENERATION, 3);
        potion("resist", "Сопротивление V", Material.SHIELD, PotionEffectType.RESISTANCE, 4);
        potion("nightvision", "Ночное зрение", Material.GOLDEN_CARROT, PotionEffectType.NIGHT_VISION, 0);
        potion("waterbreath", "Подводное дыхание", Material.PUFFERFISH, PotionEffectType.WATER_BREATHING, 0);
        potion("fireres", "Огнестойкость", Material.MAGMA_CREAM, PotionEffectType.FIRE_RESISTANCE, 0);
        potion("invis", "Невидимость", Material.GLASS, PotionEffectType.INVISIBILITY, 0);
        potion("saturation", "Насыщение", Material.COOKED_BEEF, PotionEffectType.SATURATION, 0);
        potion("glowing", "Свечение", Material.GLOWSTONE_DUST, PotionEffectType.GLOWING, 0);
        potion("slowfall", "Плавное падение", Material.PHANTOM_MEMBRANE, PotionEffectType.SLOW_FALLING, 0);
        potion("dolphin", "Грация дельфина", Material.HEART_OF_THE_SEA, PotionEffectType.DOLPHINS_GRACE, 0);
        potion("luck", "Удача X", Material.EMERALD, PotionEffectType.LUCK, 9);
        potion("absorption", "Поглощение X", Material.GOLD_BLOCK, PotionEffectType.ABSORPTION, 9);
        potion("healthboost", "Прилив здоровья X", Material.APPLE, PotionEffectType.HEALTH_BOOST, 9);
        potion("conduit", "Сила источника", Material.CONDUIT, PotionEffectType.CONDUIT_POWER, 0);

        // ===== Атрибуты (10) =====
        attr("giant", "Великан", Material.IRON_BLOCK, Attribute.SCALE, 3.0, "Размер x3");
        attr("tiny", "Малютка", Material.FERMENTED_SPIDER_EYE, Attribute.SCALE, 0.3, "Размер x0.3");
        toggle("megahealth", "Мега-здоровье", Material.ENCHANTED_GOLDEN_APPLE, "200 HP (100 сердец)",
                p -> { setAttr(p, Attribute.MAX_HEALTH, 200); p.setHealth(200); },
                p -> resetAttr(p, Attribute.MAX_HEALTH), null);
        attr("superjump", "Супер-прыжок", Material.RABBIT_FOOT, Attribute.JUMP_STRENGTH, 1.0, "Очень высокий прыжок");
        toggle("reach", "Дальняя рука", Material.FISHING_ROD, "Дальность ломания/атаки: 12 блоков",
                p -> { setAttr(p, Attribute.BLOCK_INTERACTION_RANGE, 12); setAttr(p, Attribute.ENTITY_INTERACTION_RANGE, 12); },
                p -> { resetAttr(p, Attribute.BLOCK_INTERACTION_RANGE); resetAttr(p, Attribute.ENTITY_INTERACTION_RANGE); }, null);
        attr("stepheight", "Автоподъём", Material.LEATHER_BOOTS, Attribute.STEP_HEIGHT, 2.5, "Шагаешь на 2.5 блока без прыжка");
        attr("lowgravity", "Низкая гравитация", Material.CHORUS_FRUIT, Attribute.GRAVITY, 0.02, "Гравитация в 4 раза слабее");
        attr("atkspeed", "Скорость атаки", Material.CLOCK, Attribute.ATTACK_SPEED, 100, "Без кулдауна удара");
        attr("megadamage", "Урон 100", Material.NETHERITE_SWORD, Attribute.ATTACK_DAMAGE, 100, "Базовый урон 100");
        attr("antiknock", "Антиотбрасывание", Material.OBSIDIAN, Attribute.KNOCKBACK_RESISTANCE, 1.0, "Тебя не отбрасывает");

        // ===== Движение и защита (8) =====
        toggle("fly", "Полёт", Material.FEATHER, "Режим полёта как в креативе",
                p -> { p.setAllowFlight(true); p.setFlying(true); },
                p -> {
                    if (p.getGameMode() != GameMode.CREATIVE && p.getGameMode() != GameMode.SPECTATOR) {
                        p.setFlying(false);
                        p.setAllowFlight(false);
                    }
                },
                p -> { if (!p.getAllowFlight()) p.setAllowFlight(true); });
        toggle("flyspeed", "Быстрый полёт", Material.FIREWORK_ROCKET, "Скорость полёта x5",
                p -> p.setFlySpeed(0.5f), p -> p.setFlySpeed(0.1f), null);
        toggle("walkspeed", "Быстрый бег", Material.DIAMOND_BOOTS, "Скорость ходьбы x3",
                p -> p.setWalkSpeed(0.6f), p -> p.setWalkSpeed(0.2f), null);
        flag("god", "Бессмертие", Material.TOTEM_OF_UNDYING, "Ты не получаешь урон");
        flag("nofall", "Без урона от падения", Material.HAY_BLOCK, "Падай с любой высоты");
        flag("nohunger", "Без голода", Material.BREAD, "Сытость всегда полная");
        toggle("elytraturbo", "Турбо-элитры", Material.ELYTRA, "Присядь в полёте на элитрах — ускорение", null, null, p -> {
            if (p.isGliding() && p.isSneaking()) {
                p.setVelocity(p.getVelocity().add(p.getLocation().getDirection().multiply(0.8)));
            }
        });
        toggle("magnet", "Магнит", Material.LODESTONE, "Притягивает предметы и опыт в радиусе 10", null, null, p -> {
            for (Entity en : p.getNearbyEntities(10, 10, 10)) {
                if (en instanceof Item || en instanceof ExperienceOrb) {
                    if (en instanceof Item it) it.setPickupDelay(0);
                    Vector v = p.getLocation().add(0, 0.5, 0).toVector().subtract(en.getLocation().toVector()).multiply(0.3);
                    en.setVelocity(v);
                }
            }
        });

        // ===== Эффекты ударов (11) =====
        flag("onehit", "Убийство с одного удара", Material.NETHERITE_AXE, "Любой удар смертелен");
        flag("lightninghit", "Молния при ударе", Material.IRON_BARS, "Бьёт молнией цель");
        flag("firehit", "Поджог при ударе", Material.FLINT_AND_STEEL, "Цель загорается");
        flag("freezehit", "Заморозка при ударе", Material.POWDER_SNOW_BUCKET, "Цель замерзает");
        flag("poisonhit", "Яд при ударе", Material.SPIDER_EYE, "Отравление III на 10 сек");
        flag("witherhit", "Иссушение при ударе", Material.WITHER_SKELETON_SKULL, "Иссушение III на 10 сек");
        flag("launchhit", "Подброс при ударе", Material.PISTON, "Цель взлетает вверх");
        flag("vampire", "Вампиризм", Material.RED_DYE, "+2 сердца за каждый удар");
        flag("explosivehit", "Взрыв при ударе", Material.TNT, "Взрыв на месте цели (блоки целы)");
        flag("knockbackhit", "Мощный отброс", Material.SLIME_BLOCK, "Сильно отбрасывает цель");
        flag("thorns", "Шипы", Material.CACTUS, "Обидчики получают двойной урон");

        // ===== Ауры (5) — действуют на мобов, не на игроков =====
        toggle("killaura", "Аура смерти", Material.IRON_SWORD, "Бьёт мобов в радиусе 6", null, null,
                p -> mobsAround(p, 6).forEach(le -> le.damage(10, p)));
        toggle("fireaura", "Огненная аура", Material.CAMPFIRE, "Поджигает мобов в радиусе 8", null, null,
                p -> mobsAround(p, 8).forEach(le -> le.setFireTicks(100)));
        toggle("pushaura", "Аура отталкивания", Material.STICKY_PISTON, "Раскидывает мобов в радиусе 6", null, null, p ->
                mobsAround(p, 6).forEach(le -> {
                    Vector d = le.getLocation().toVector().subtract(p.getLocation().toVector());
                    if (d.lengthSquared() > 0.01) {
                        d.normalize().multiply(1.2).setY(0.4);
                        le.setVelocity(d);
                    }
                }));
        toggle("lightningaura", "Грозовая аура", Material.TRIDENT, "Молнии в мобов в радиусе 10", null, null, p -> {
            if (tickCount % 20 != 0) return;
            List<LivingEntity> list = mobsAround(p, 10);
            for (int i = 0; i < Math.min(2, list.size()); i++) {
                p.getWorld().strikeLightning(list.get(i).getLocation());
            }
        });
        toggle("freezeaura", "Ледяная аура", Material.BLUE_ICE, "Замораживает мобов в радиусе 8", null, null,
                p -> mobsAround(p, 8).forEach(le -> le.setFreezeTicks(300)));

        // ===== Инструменты и жезлы (10) =====
        flag("instamine", "Мгновенная добыча", Material.DIAMOND_PICKAXE, "Любой блок ломается сразу");
        flag("autopickup", "Автоподбор", Material.HOPPER, "Дроп сразу в инвентарь");
        flag("doubledrops", "Двойной дроп", Material.CHEST, "Дроп из блоков x2");
        flag("fireballwand", "Жезл фаерболов", Material.BLAZE_ROD, "ПКМ с блейз-стержнем — фаербол");
        flag("lightningwand", "Жезл молний", Material.STICK, "ПКМ с палкой — молния в точку взгляда");
        flag("tntcannon", "Пушка TNT", Material.DISPENSER, "ПКМ с порохом — выстрел динамитом");
        flag("arrowrain", "Дождь стрел", Material.ARROW, "ПКМ с пером — ливень стрел в точку взгляда");
        flag("witherskull", "Жезл черепов", Material.NETHER_STAR, "ПКМ со звездой Нижнего мира — череп иссушителя");
        flag("meteorwand", "Метеоритный дождь", Material.FIRE_CHARGE, "ПКМ с огненным зарядом — метеориты");
        toggle("vanish", "Ваниш", Material.ENDER_EYE, "Скрывает тебя от всех игроков",
                p -> {
                    vanished.add(p.getUniqueId());
                    for (Player o : Bukkit.getOnlinePlayers()) if (o != p) o.hidePlayer(this, p);
                },
                p -> {
                    vanished.remove(p.getUniqueId());
                    for (Player o : Bukkit.getOnlinePlayers()) o.showPlayer(this, p);
                }, null);

        // ===== Следы из частиц (8) =====
        trail("trail_flame", "След: пламя", Material.ORANGE_DYE, Particle.FLAME);
        trail("trail_heart", "След: сердца", Material.PINK_DYE, Particle.HEART);
        trail("trail_endrod", "След: стержни Энда", Material.END_ROD, Particle.END_ROD);
        trail("trail_cloud", "След: облака", Material.WHITE_WOOL, Particle.CLOUD);
        trail("trail_soul", "След: души", Material.SOUL_LANTERN, Particle.SOUL_FIRE_FLAME);
        trail("trail_portal", "След: портал", Material.CRYING_OBSIDIAN, Particle.PORTAL);
        trail("trail_totem", "След: тотем", Material.GOLD_NUGGET, Particle.TOTEM_OF_UNDYING);
        trail("trail_spark", "След: искры", Material.LIGHT_BLUE_DYE, Particle.ELECTRIC_SPARK);

        // ===== Режимы игры (4) =====
        action("gm_creative", "Креатив", Material.GRASS_BLOCK, "Сменить режим на креатив", p -> p.setGameMode(GameMode.CREATIVE));
        action("gm_survival", "Выживание", Material.IRON_SWORD, "Сменить режим на выживание", p -> p.setGameMode(GameMode.SURVIVAL));
        action("gm_spectator", "Наблюдатель", Material.ENDER_EYE, "Сменить режим на наблюдателя", p -> p.setGameMode(GameMode.SPECTATOR));
        action("gm_adventure", "Приключение", Material.MAP, "Сменить режим на приключение", p -> p.setGameMode(GameMode.ADVENTURE));

        // ===== Игрок (7) =====
        action("heal", "Лечение", Material.GLISTERING_MELON_SLICE, "Полностью восстановить здоровье", p -> {
            AttributeInstance max = p.getAttribute(Attribute.MAX_HEALTH);
            p.setHealth(max != null ? max.getValue() : 20);
        });
        action("feed", "Накормить", Material.COOKED_BEEF, "Полная сытость", p -> { p.setFoodLevel(20); p.setSaturation(20f); });
        action("extinguish", "Потушить", Material.WATER_BUCKET, "Убрать огонь и заморозку", p -> { p.setFireTicks(0); p.setFreezeTicks(0); });
        action("cleareffects", "Снять эффекты", Material.MILK_BUCKET, "Убрать все эффекты зелий",
                p -> new ArrayList<>(p.getActivePotionEffects()).forEach(ef -> p.removePotionEffect(ef.getType())));
        action("xp50", "+50 уровней", Material.EXPERIENCE_BOTTLE, "Добавить 50 уровней опыта", p -> p.giveExpLevels(50));
        action("repair", "Починить всё", Material.ANVIL, "Чинит все вещи в инвентаре", p -> {
            for (ItemStack it : p.getInventory().getContents()) {
                if (it == null || it.getType().isAir()) continue;
                ItemMeta meta = it.getItemMeta();
                if (meta instanceof Damageable d) { d.setDamage(0); it.setItemMeta(meta); }
            }
        });
        action("unbreakable", "Неразрушимый предмет", Material.BEDROCK, "Предмет в руке станет неразрушимым", p -> {
            ItemStack h = p.getInventory().getItemInMainHand();
            if (h.getType().isAir()) { p.sendMessage(t("Возьми предмет в руку.", NamedTextColor.RED)); return; }
            ItemMeta meta = h.getItemMeta();
            meta.setUnbreakable(true);
            h.setItemMeta(meta);
        });

        // ===== Предметы (9) =====
        action("godarmor", "Божья броня", Material.NETHERITE_CHESTPLATE, "Незеритовая броня с чарами 10 уровня", p -> {
            p.getInventory().setHelmet(gear(Material.NETHERITE_HELMET, Enchantment.PROTECTION, 10, Enchantment.UNBREAKING, 10,
                    Enchantment.MENDING, 1, Enchantment.RESPIRATION, 5, Enchantment.AQUA_AFFINITY, 1, Enchantment.THORNS, 5));
            p.getInventory().setChestplate(gear(Material.NETHERITE_CHESTPLATE, Enchantment.PROTECTION, 10,
                    Enchantment.UNBREAKING, 10, Enchantment.MENDING, 1, Enchantment.THORNS, 5));
            p.getInventory().setLeggings(gear(Material.NETHERITE_LEGGINGS, Enchantment.PROTECTION, 10,
                    Enchantment.UNBREAKING, 10, Enchantment.MENDING, 1, Enchantment.SWIFT_SNEAK, 5));
            p.getInventory().setBoots(gear(Material.NETHERITE_BOOTS, Enchantment.PROTECTION, 10, Enchantment.UNBREAKING, 10,
                    Enchantment.MENDING, 1, Enchantment.FEATHER_FALLING, 10, Enchantment.DEPTH_STRIDER, 3, Enchantment.SOUL_SPEED, 3));
        });
        action("godsword", "Божий меч", Material.NETHERITE_SWORD, "Меч: острота 50, добыча 10, поджог 5",
                p -> give(p, gear(Material.NETHERITE_SWORD, Enchantment.SHARPNESS, 50, Enchantment.LOOTING, 10,
                        Enchantment.FIRE_ASPECT, 5, Enchantment.KNOCKBACK, 5, Enchantment.SWEEPING_EDGE, 10, Enchantment.MENDING, 1)));
        action("godpickaxe", "Божья кирка", Material.NETHERITE_PICKAXE, "Кирка: эффективность 50, удача 10",
                p -> give(p, gear(Material.NETHERITE_PICKAXE, Enchantment.EFFICIENCY, 50, Enchantment.FORTUNE, 10, Enchantment.MENDING, 1)));
        action("godbow", "Божий лук", Material.BOW, "Лук: сила 20, бесконечность + 64 стрелы",
                p -> {
                    give(p, gear(Material.BOW, Enchantment.POWER, 20, Enchantment.PUNCH, 5, Enchantment.FLAME, 1,
                            Enchantment.INFINITY, 1, Enchantment.MENDING, 1));
                    give(p, new ItemStack(Material.ARROW, 64));
                });
        action("megamace", "Мега-булава", Material.MACE, "Убивает с 1 удара, золото-белые эффекты",
                p -> give(p, megaMace()));
        action("gapples", "Золотые яблоки", Material.ENCHANTED_GOLDEN_APPLE, "64 зачарованных золотых яблока",
                p -> give(p, new ItemStack(Material.ENCHANTED_GOLDEN_APPLE, 64)));
        action("totems", "Тотемы бессмертия", Material.TOTEM_OF_UNDYING, "16 тотемов",
                p -> give(p, new ItemStack(Material.TOTEM_OF_UNDYING, 16)));
        action("rockets", "Фейерверки", Material.FIREWORK_ROCKET, "64 ракеты для элитр",
                p -> give(p, new ItemStack(Material.FIREWORK_ROCKET, 64)));
        action("elytra", "Вечные элитры", Material.ELYTRA, "Неразрушимые элитры",
                p -> give(p, gear(Material.ELYTRA, Enchantment.UNBREAKING, 10, Enchantment.MENDING, 1)));

        // ===== Телепорт и мобы (4) =====
        actionC("launchup", "Запуск в небо", Material.SHULKER_SHELL, "Выстрелить вверх (плавное падение 20 сек)", p -> {
            p.setVelocity(new Vector(0, 4, 0));
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 400, 0));
        });
        actionC("tptarget", "ТП в точку взгляда", Material.ENDER_PEARL, "Телепорт до 200 блоков", p -> {
            Location eye = p.getEyeLocation();
            RayTraceResult res = p.getWorld().rayTraceBlocks(eye, eye.getDirection(), 200);
            Location dest;
            if (res != null && res.getHitBlockFace() != null) {
                dest = res.getHitPosition().toLocation(p.getWorld()).add(res.getHitBlockFace().getDirection().multiply(0.6));
            } else {
                dest = eye.clone().add(eye.getDirection().multiply(100));
            }
            dest.setYaw(p.getLocation().getYaw());
            dest.setPitch(p.getLocation().getPitch());
            p.teleport(dest);
        });
        action("tptop", "ТП на поверхность", Material.SCAFFOLDING, "Телепорт на верхний блок", p -> {
            Location l = p.getLocation();
            l.setY(p.getWorld().getHighestBlockYAt(l) + 1);
            p.teleport(l);
        });
        action("killmobs", "Убить врагов", Material.SKELETON_SKULL, "Убрать всех враждебных мобов в радиусе 64", p -> {
            int n = 0;
            for (Entity en : p.getNearbyEntities(64, 64, 64)) {
                if (en instanceof Monster) { en.remove(); n++; }
            }
            p.sendMessage(t("Убрано мобов: " + n, NamedTextColor.GOLD));
        });

        // ===== Мир (6) =====
        action("day", "День", Material.SUNFLOWER, "Установить день", p -> p.getWorld().setTime(1000));
        action("night", "Ночь", Material.BLACK_WOOL, "Установить ночь", p -> p.getWorld().setTime(13000));
        action("clearweather", "Ясная погода", Material.LIGHT_BLUE_WOOL, "Убрать дождь и грозу", p -> {
            p.getWorld().setStorm(false);
            p.getWorld().setThundering(false);
        });
        action("thunder", "Гроза", Material.LIGHTNING_ROD, "Включить грозу", p -> {
            p.getWorld().setStorm(true);
            p.getWorld().setThundering(true);
        });
        actionC("explosion", "Взрыв в точке взгляда", Material.TNT_MINECART, "Мощный взрыв (сила 6) в точку взгляда",
                p -> p.getWorld().createExplosion(lookTarget(p, 120), 6f, false, true));
        actionC("lightningstorm", "Шторм молний", Material.TRIDENT, "15 ударов молний вокруг тебя", p -> {
            World w = p.getWorld();
            ThreadLocalRandom r = ThreadLocalRandom.current();
            for (int i = 0; i < 15; i++) {
                double dx = r.nextDouble(-20, 20), dz = r.nextDouble(-20, 20);
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    if (!p.isOnline()) return;
                    Location l = p.getLocation().add(dx, 0, dz);
                    l.setY(w.getHighestBlockYAt(l) + 1);
                    w.strikeLightning(l);
                }, i * 3L);
            }
        });
    }

    // ------------------------------------------------------------------ функции из Meteor Client / Meteorist (32)

    private void registerMeteorFeatures() {
        // --- Прикосновение Мидаса ---
        flag("midas", "Прикосновение Мидаса", Material.GOLD_BLOCK,
                "ПКМ по мобу или игроку — мгновенная смерть и золотая статуя по размеру хитбокса");
        // --- Движение ---
        toggle("airjump", "Воздушные прыжки", Material.WIND_CHARGE, "Прыгай в воздухе сколько угодно (Meteor: AirJump)",
                p -> p.setAllowFlight(true),
                p -> {
                    if (p.getGameMode() != GameMode.CREATIVE && p.getGameMode() != GameMode.SPECTATOR && !isOn(p, "fly")) {
                        p.setFlying(false);
                        p.setAllowFlight(false);
                    }
                },
                p -> {
                    if (!isOn(p, "fly") && !p.getAllowFlight()) p.setAllowFlight(true);
                });
        flag("longjump", "Длинный прыжок", Material.GOLDEN_BOOTS, "Прыжок с сильным рывком вперёд (Meteor: LongJump)");
        flag("spider", "Паук", Material.COBWEB, "Смотри на стену и прыгай — лезешь вверх, присядь чтобы слезть (Meteor: Spider)");
        flag("fastclimb", "Быстрый подъём", Material.LADDER, "Быстро лезешь по лестницам, лозам, если смотришь вверх (Meteor: FastClimb)");
        toggle("jesus", "Хождение по воде", Material.LILY_PAD, "Ходи по воде и лаве, присядь чтобы нырнуть (Meteor: Jesus)",
                null, this::restoreFakes, null);
        flag("scaffold", "Скаффолд", Material.SCAFFOLDING, "Блок из руки ставится под ноги на ходу (Meteor: Scaffold)");
        flag("autojump", "Автопрыжок", Material.RABBIT_FOOT, "Прыгаешь сам при ходьбе (Meteor: AutoJump)");
        toggle("autosprint", "Авто-спринт", Material.IRON_BOOTS, "Всегда бежишь (Meteor: Sprint)", null, null, p -> {
            if (!p.isSprinting() && p.getFoodLevel() > 6 && !p.isSneaking()) p.setSprinting(true);
        });
        toggle("antivoid", "Анти-бездна", Material.END_PORTAL_FRAME, "Не даёт упасть в бездну (Meteor: AntiVoid)",
                null, p -> safeLoc.remove(p.getUniqueId()), p -> {
                    Location l = p.getLocation();
                    World w = l.getWorld();
                    if (p.isOnGround() && l.getY() > w.getMinHeight()) safeLoc.put(p.getUniqueId(), l.clone());
                    if (l.getY() < w.getMinHeight() + 2) {
                        Location s = safeLoc.get(p.getUniqueId());
                        p.setFallDistance(0f);
                        if (s != null) {
                            p.setVelocity(new Vector(0, 0, 0));
                            p.teleport(s);
                        } else {
                            p.setVelocity(new Vector(0, 2, 0));
                        }
                    }
                });
        flag("clicktp", "Клик-ТП", Material.COMPASS, "ПКМ с компасом — телепорт в точку взгляда до 100 блоков (Meteor: ClickTP)");
        flag("tridentboost", "Буст трезубца", Material.TRIDENT, "Рывок с трезубцем (Лояльность) в 4 раза мощнее (Meteor: TridentBoost)");
        flag("safewalk", "Безопасная ходьба", Material.WHITE_CARPET, "Не даёт упасть с края блока (Meteor: SafeWalk)");
        toggle("freecam", "Фрикам", Material.SPYGLASS, "Лети камерой сквозь стены, при выключении вернёшься назад (Meteor: Freecam)",
                p -> {
                    freecamLoc.put(p.getUniqueId(), p.getLocation());
                    freecamMode.put(p.getUniqueId(), p.getGameMode());
                    p.setGameMode(GameMode.SPECTATOR);
                },
                p -> {
                    Location loc = freecamLoc.remove(p.getUniqueId());
                    GameMode gm = freecamMode.remove(p.getUniqueId());
                    if (loc != null) p.teleport(loc);
                    if (gm != null) p.setGameMode(gm);
                }, null);

        // --- Бой ---
        toggle("autototem", "Авто-тотем", Material.TOTEM_OF_UNDYING, "Тотем из инвентаря сам встаёт в левую руку (Meteor: AutoTotem)", null, null, p -> {
            PlayerInventory inv = p.getInventory();
            if (inv.getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) return;
            for (int i = 0; i < 36; i++) {
                ItemStack it = inv.getItem(i);
                if (it != null && it.getType() == Material.TOTEM_OF_UNDYING) {
                    ItemStack totem = it.clone();
                    ItemStack old = inv.getItemInOffHand().clone();
                    inv.setItemInOffHand(totem);
                    inv.setItem(i, old.getType().isAir() ? null : old);
                    return;
                }
            }
        });
        toggle("autoarmor", "Авто-броня", Material.IRON_CHESTPLATE, "Надевает лучшую броню из инвентаря (Meteor: AutoArmor)", null, null, this::autoArmor);
        flag("crits", "Криты", Material.DIAMOND_SWORD, "Удары наносят x1.5 урона с частицами крита (Meteor: Criticals)");
        flag("homing", "Самонаведение стрел", Material.CROSSBOW, "Стрелы летят в ближайшую цель (Meteor: BowAimbot)");

        // --- Игрок ---
        toggle("autoeat", "Авто-еда", Material.COOKED_CHICKEN, "Ест еду из инвентаря, когда голоден (Meteor: AutoEat)", null, null, p -> {
            if (p.getFoodLevel() > 14) return;
            PlayerInventory inv = p.getInventory();
            for (int i = 0; i < 36; i++) {
                ItemStack it = inv.getItem(i);
                if (it != null && it.getType().isEdible() && !BAD_FOOD.contains(it.getType())) {
                    p.setFoodLevel(Math.min(20, p.getFoodLevel() + 6));
                    p.setSaturation(Math.min(20f, p.getSaturation() + 6f));
                    consumeOne(inv, i);
                    p.getWorld().playSound(p.getLocation(), Sound.ENTITY_GENERIC_EAT, 1f, 1f);
                    return;
                }
            }
        });
        toggle("autogap", "Авто-золотое яблоко", Material.GOLDEN_APPLE, "Ест золотое яблоко при здоровье ≤ 5 сердец (Meteor: AutoGap)", null, null, p -> {
            if (p.getHealth() > 10 || p.hasPotionEffect(PotionEffectType.REGENERATION)) return;
            PlayerInventory inv = p.getInventory();
            for (int i = 0; i < 36; i++) {
                ItemStack it = inv.getItem(i);
                if (it == null) continue;
                boolean ench = it.getType() == Material.ENCHANTED_GOLDEN_APPLE;
                if (!ench && it.getType() != Material.GOLDEN_APPLE) continue;
                consumeOne(inv, i);
                p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, ench ? 400 : 100, 1));
                p.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 2400, ench ? 3 : 0));
                if (ench) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 6000, 0));
                    p.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 6000, 0));
                }
                p.getWorld().playSound(p.getLocation(), Sound.ENTITY_GENERIC_EAT, 1f, 1f);
                return;
            }
        });
        toggle("autorepair", "Авто-ремонт", Material.IRON_INGOT, "Постепенно чинит броню и предметы в руках (Meteor: AutoMend)", null, null, p -> {
            PlayerInventory inv = p.getInventory();
            List<ItemStack> list = new ArrayList<>(List.of(inv.getArmorContents()));
            list.add(inv.getItemInMainHand());
            list.add(inv.getItemInOffHand());
            for (ItemStack it : list) {
                if (it == null || it.getType().isAir()) continue;
                ItemMeta meta = it.getItemMeta();
                if (meta instanceof Damageable d && d.getDamage() > 0) {
                    d.setDamage(Math.max(0, d.getDamage() - 20));
                    it.setItemMeta(meta);
                }
            }
        });
        flag("autotool", "Авто-инструмент", Material.IRON_PICKAXE, "Берёт лучший инструмент из хотбара при добыче (Meteor: AutoTool)");
        toggle("replenish", "Пополнение хотбара", Material.HOPPER_MINECART, "Докладывает предметы в хотбар из инвентаря (Meteor: AutoReplenish)", null, null, p -> {
            PlayerInventory inv = p.getInventory();
            for (int i = 0; i < 9; i++) {
                ItemStack it = inv.getItem(i);
                if (it == null || it.getType().isAir() || it.getMaxStackSize() <= 1) continue;
                if (it.getAmount() > it.getMaxStackSize() / 2) continue;
                for (int j = 9; j < 36; j++) {
                    ItemStack o = inv.getItem(j);
                    if (o == null || !it.isSimilar(o)) continue;
                    int take = Math.min(it.getMaxStackSize() - it.getAmount(), o.getAmount());
                    it.setAmount(it.getAmount() + take);
                    if (o.getAmount() - take <= 0) inv.setItem(j, null);
                    else o.setAmount(o.getAmount() - take);
                    break;
                }
            }
        });
        flag("autorespawn", "Авто-респавн", Material.RESPAWN_ANCHOR, "Возрождение сразу после смерти (Meteor: AutoRespawn)");
        toggle("nodebuff", "Анти-дебафф", Material.MILK_BUCKET, "Снимает вредные эффекты: слепота, яд, слабость и др. (Meteor: NoStatusEffects)", null, null, p -> {
            for (PotionEffectType ty : DEBUFFS) p.removePotionEffect(ty);
        });

        // --- Мир ---
        toggle("nuker", "Нукер", Material.DIAMOND_SHOVEL, "Ломает блоки в радиусе 3 вокруг тебя (Meteor: Nuker)", null, null, this::nuke);
        flag("veinminer", "Жилорубка", Material.DIAMOND_ORE, "Ломает всю жилу руды или дерево разом, присядь чтобы отключить (Meteor: VeinMiner)");
        toggle("autobreed", "Авто-разведение", Material.WHEAT, "Животные рядом сами входят в режим любви (Meteor: AutoBreed)", null, null, p -> {
            for (Entity en : p.getNearbyEntities(8, 8, 8)) {
                if (en instanceof Animals a && a.isAdult() && a.canBreed()) a.setLoveModeTicks(600);
            }
        });
        toggle("autoshear", "Авто-стрижка", Material.SHEARS, "Стрижёт овец рядом (Meteor: AutoShearer)", null, null, p -> {
            for (Entity en : p.getNearbyEntities(6, 6, 6)) {
                if (en instanceof Sheep sh && sh.isAdult() && !sh.isSheared()) {
                    sh.setSheared(true);
                    DyeColor c = sh.getColor() == null ? DyeColor.WHITE : sh.getColor();
                    Material wool = Material.valueOf(c.name() + "_WOOL");
                    sh.getWorld().dropItemNaturally(sh.getLocation(), new ItemStack(wool, ThreadLocalRandom.current().nextInt(1, 4)));
                    sh.getWorld().playSound(sh.getLocation(), Sound.ENTITY_SHEEP_SHEAR, 1f, 1f);
                }
            }
        });
        toggle("esp", "Подсветка мобов", Material.SPECTRAL_ARROW, "Мобы в радиусе 48 светятся сквозь стены, видно всем (Meteor: ESP)",
                null,
                p -> {
                    Set<UUID> g = espGlowed.remove(p.getUniqueId());
                    if (g == null) return;
                    for (UUID id : g) {
                        Entity en = Bukkit.getEntity(id);
                        if (en != null) en.setGlowing(false);
                    }
                },
                p -> {
                    Set<UUID> g = espGlowed.computeIfAbsent(p.getUniqueId(), k -> new HashSet<>());
                    for (LivingEntity le : mobsAround(p, 48)) {
                        if (!le.isGlowing()) {
                            le.setGlowing(true);
                            g.add(le.getUniqueId());
                        }
                    }
                });
        action("drain", "Осушитель", Material.SPONGE, "Убирает воду и лаву в радиусе 8 (Meteor: LiquidFiller)", p -> {
            Location l = p.getLocation();
            World w = p.getWorld();
            for (int dx = -8; dx <= 8; dx++)
                for (int dy = -8; dy <= 8; dy++)
                    for (int dz = -8; dz <= 8; dz++) {
                        Block b = w.getBlockAt(l.getBlockX() + dx, l.getBlockY() + dy, l.getBlockZ() + dz);
                        if (b.isLiquid()) b.setType(Material.AIR, false);
                    }
        });
        action("clearitems", "Очистка предметов", Material.CAULDRON, "Удаляет все выпавшие предметы в этом мире (Meteorist: Despawner)", p -> {
            int n = 0;
            for (Item it : p.getWorld().getEntitiesByClass(Item.class)) { it.remove(); n++; }
            p.sendMessage(t("Удалено предметов: " + n, NamedTextColor.GOLD));
        });
        action("surround", "Окружение", Material.OBSIDIAN, "Обсидиан вокруг ног с 4 сторон (Meteor: Surround)", p -> {
            Block feet = p.getLocation().getBlock();
            for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
                Block b = feet.getRelative(f);
                if (b.getType().isAir()) b.setType(Material.OBSIDIAN);
            }
        });
    }
}
