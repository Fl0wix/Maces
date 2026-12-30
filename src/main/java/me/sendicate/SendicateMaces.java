package me.sendicate;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Team;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.*;

public class SendicateMaces extends JavaPlugin implements Listener {

    private static final String TWILIGHT = "twilight", TIDE = "tidebreaker", SHARUR = "sharur";

    private static final class State {
        double charge;
        int underwaterTicks;
        long lastFight, lastRiptide;
        long ultTicks;      // remaining, 0 = off
        boolean leftWater, barShown;
        String oldTeam;
    }

    private final Map<UUID, State> states = new HashMap<>();
    private NamespacedKey idKey, healthKey;
    private Enchantment lunge;
    private final Set<String> crafted = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        idKey = new NamespacedKey(this, "mace");
        healthKey = new NamespacedKey(this, "sharur_health");
        lunge = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)
                .get(NamespacedKey.minecraft("lunge"));
        crafted.addAll(YamlConfiguration.loadConfiguration(craftedFile()).getStringList("crafted"));
        addRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 10L, 10L);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            State s = state(p);
            removeGlow(p, s);
            hideBar(p, s);
            setExtraHealth(p, false);
        }
    }

    private State state(Player p) {
        return states.computeIfAbsent(p.getUniqueId(), k -> new State());
    }

    // ---------------- items & recipes ----------------

    private ItemStack createMace(String id) {
        ItemStack item = new ItemStack(Material.MACE);
        ItemMeta m = item.getItemMeta();
        String name = switch (id) {
            case TWILIGHT -> "Twilight Mace";
            case TIDE -> "Tidebreaker";
            default -> "Sharur";
        };
        int color = switch (id) {
            case TWILIGHT -> 0xA64DFF;
            case TIDE -> 0x29C5FF;
            default -> 0xFFB627;
        };
        m.displayName(Component.text(name, TextColor.color(color))
                .decoration(TextDecoration.ITALIC, false).decorate(TextDecoration.BOLD));
        m.setUnbreakable(true);
        m.setItemModel(new NamespacedKey("sendicate", id));
        m.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, id);
        if (id.equals(TIDE)) m.addEnchant(Enchantment.RIPTIDE, 4, true);
        if (id.equals(SHARUR)) {
            m.addEnchant(Enchantment.FIRE_ASPECT, 2, true);
            m.addEnchant(Enchantment.SHARPNESS, 7, true);
        }
        item.setItemMeta(m);
        return item;
    }

    private String maceId(ItemStack item) {
        if (item == null || item.getType() != Material.MACE || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
    }

    private void addRecipes() {
        ShapedRecipe t = new ShapedRecipe(new NamespacedKey(this, TWILIGHT), createMace(TWILIGHT));
        t.shape("NEN", "EME", "NEN");
        t.setIngredient('N', Material.NETHERITE_INGOT);
        t.setIngredient('E', Material.ECHO_SHARD);
        t.setIngredient('M', Material.MACE);

        ShapedRecipe w = new ShapedRecipe(new NamespacedKey(this, TIDE), createMace(TIDE));
        w.shape("NHN", "HMH", "NHN");
        w.setIngredient('N', Material.NETHERITE_INGOT);
        w.setIngredient('H', Material.HEART_OF_THE_SEA);
        w.setIngredient('M', Material.MACE);

        ShapedRecipe s = new ShapedRecipe(new NamespacedKey(this, SHARUR), createMace(SHARUR));
        s.shape("ANA", "GMG", "ANA");
        s.setIngredient('A', Material.ENCHANTED_GOLDEN_APPLE);
        s.setIngredient('N', Material.NETHERITE_INGOT);
        s.setIngredient('G', Material.GOLD_BLOCK);
        s.setIngredient('M', Material.MACE);

        Bukkit.addRecipe(t);
        Bukkit.addRecipe(w);
        Bukkit.addRecipe(s);
    }

    // ---------------- one of each, then no more ----------------

    private File craftedFile() { return new File(getDataFolder(), "crafted.yml"); }

    private void saveCrafted() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("crafted", new ArrayList<>(crafted));
        try { y.save(craftedFile()); }
        catch (IOException ex) { getLogger().severe("Could not save crafted.yml: " + ex.getMessage()); }
    }

    private boolean blocked(ItemStack result) {
        if (result == null) return false;
        String id = maceId(result);
        if (id != null) return crafted.contains(id);
        return result.getType() == Material.MACE && crafted.size() >= 3
                && getConfig().getBoolean("block-normal-mace-when-all-crafted", true);
    }

    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack i : e.getInventory().getMatrix())
            if (maceId(i) != null) { e.getInventory().setResult(null); return; }
        if (blocked(e.getInventory().getResult())) e.getInventory().setResult(null);
    }

    // legendary maces are handed over by hand so shift-clicks etc. can't make two
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTake(CraftItemEvent e) {
        ItemStack result = e.getInventory().getResult();
        if (blocked(result)) { e.setCancelled(true); return; }
        String id = maceId(result);
        if (id == null || !(e.getWhoClicked() instanceof Player p)) return;
        e.setCancelled(true);
        if (p.getInventory().firstEmpty() == -1) {
            p.sendMessage(Component.text("Free up an inventory slot first.", NamedTextColor.RED));
            return;
        }
        ItemStack[] matrix = e.getInventory().getMatrix();
        for (ItemStack i : matrix)
            if (i != null && !i.isEmpty()) i.setAmount(i.getAmount() - 1);
        e.getInventory().setMatrix(matrix);
        e.getInventory().setResult(null);
        p.getInventory().addItem(createMace(id));
        crafted.add(id);
        saveCrafted();
        announce(p, result);
    }

    private void announce(Player p, ItemStack mace) {
        int left = 3 - crafted.size();
        Bukkit.broadcast(Component.text(p.getName() + " has obtained ", NamedTextColor.GOLD)
                .append(mace.getItemMeta().displayName())
                .append(Component.text(left > 0 ? "! " + left + "/3 remaining" : "!", NamedTextColor.GOLD)));
        if (left == 0)
            Bukkit.broadcast(Component.text("All the weapons have been crafted!", NamedTextColor.RED));
    }

    @EventHandler
    public void onCrafter(CrafterCraftEvent e) {
        if (maceId(e.getResult()) != null || blocked(e.getResult())) e.setCancelled(true);
    }

    @EventHandler
    public void onGrind(PrepareGrindstoneEvent e) {
        for (ItemStack i : e.getInventory().getContents())
            if (maceId(i) != null) { e.setResult(null); return; }
    }

    // ---------------- combat ----------------

    // runs BEFORE damage is worked out, so the shield is already down (armor still applies)
    @EventHandler(ignoreCancelled = true)
    public void onPreAttack(PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (!TWILIGHT.equals(maceId(p.getInventory().getItemInMainHand()))) return;
        if (!(e.getAttacked() instanceof Player v)) return;
        boolean smash = isSmash(p);
        if (v.isHandRaised() && v.getActiveItem().getType() == Material.SHIELD) {
            v.clearActiveItem();
            if (!smash) v.setCooldown(Material.SHIELD, 5);
        }
        if (smash) {
            v.setCooldown(Material.SHIELD, 60);
            v.getWorld().playSound(v.getLocation(), Sound.ITEM_SHIELD_BREAK, 1f, 0.8f);
        }
    }

    private boolean isSmash(Player p) {
        return p.getFallDistance() > 1.5f && !p.isGliding();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity v)) return;
        State s = state(p);

        if (v instanceof Player || getConfig().getBoolean("mobs-count-as-fighting")) {
            s.lastFight = System.currentTimeMillis();
            if (hasMace(p, TIDE) && p.isUnderWater() && s.ultTicks == 0
                    && s.underwaterTicks >= getConfig().getInt("seconds-underwater-first") * 20) {
                s.charge = Math.min(100, s.charge + getConfig().getDouble("charge-per-hit"));
            }
        }

        ItemStack held = p.getInventory().getItemInMainHand();
        String id = maceId(held);
        if (id == null || !isSmash(p)) return;

        if (id.equals(TIDE) && s.ultTicks > 0) e.setDamage(e.getDamage() * 1.2);

        Location at = v.getLocation().add(0, 1, 0);
        boolean wind = held.containsEnchantment(Enchantment.WIND_BURST);
        if (id.equals(TWILIGHT)) {
            dust(at, 0x8A2BE2, 14);
            if (wind) dust(at, 0x101010, 12);
            else at.getWorld().spawnParticle(Particle.WITCH, at, 8, 0.5, 0.5, 0.5, 0);
        } else if (id.equals(TIDE) && wind) {
            dust(at, 0x1E6BFF, 18);
        }
    }

    private void dust(Location at, int rgb, int count) {
        at.getWorld().spawnParticle(Particle.DUST, at, count, 0.6, 0.6, 0.6, 0,
                new Particle.DustOptions(Color.fromRGB(rgb), 1.2f));
    }

    // Riptide does nothing on a mace in vanilla, so it's done here
    @EventHandler
    public void onRiptide(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null
                && e.getClickedBlock().getType().isInteractable()) return;
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!TIDE.equals(maceId(item)) || !(p.isInWater() || p.isInRain())) return;
        State s = state(p);
        long now = System.currentTimeMillis();
        if (now - s.lastRiptide < getConfig().getInt("riptide-cooldown-ticks") * 50L) return;
        s.lastRiptide = now;
        p.setVelocity(p.getLocation().getDirection().multiply(3.0));
        p.startRiptideAttack(20, 8f, item);
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_TRIDENT_RIPTIDE_3, 1f, 1f);
    }

    // ---------------- passives, bar, ultimate ----------------

    private boolean hasMace(Player p, String id) {
        if (id.equals(maceId(p.getItemOnCursor()))) return true;
        for (ItemStack i : p.getInventory().getContents())
            if (id.equals(maceId(i))) return true;
        return false;
    }

    private void effect(Player p, PotionEffectType type, int level) {
        p.addPotionEffect(new PotionEffect(type, 40, level - 1, true, false, true));
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isDead()) continue;
            stripLunge(p);
            State s = state(p);
            World w = p.getWorld();
            boolean night = w.getEnvironment() == World.Environment.NORMAL
                    && w.getTime() >= 13000 && w.getTime() < 23000;

            if (night && hasMace(p, TWILIGHT)) {
                effect(p, PotionEffectType.STRENGTH, 1);
                effect(p, PotionEffectType.SPEED, 3);
            }
            boolean sharur = hasMace(p, SHARUR);
            setExtraHealth(p, sharur);
            if (sharur) {
                effect(p, PotionEffectType.STRENGTH, 2);
                effect(p, PotionEffectType.SPEED, 2);
                effect(p, PotionEffectType.RESISTANCE, 1);
            }

            boolean tide = hasMace(p, TIDE);
            if (tide) {
                effect(p, PotionEffectType.WATER_BREATHING, 1);
                effect(p, PotionEffectType.SPEED, 1);
            }

            if (s.ultTicks > 0) {
                tickUltimate(p, s);
                continue;
            }
            s.underwaterTicks = p.isUnderWater() ? s.underwaterTicks + 10 : 0;
            boolean fighting = System.currentTimeMillis() - s.lastFight
                    < getConfig().getInt("combat-seconds") * 1000L;
            if (tide && fighting && s.underwaterTicks >= getConfig().getInt("seconds-underwater-first") * 20)
                s.charge = Math.min(100, s.charge + getConfig().getDouble("charge-per-second") / 2);

            if (tide && s.charge > 0) showBar(p, s);
            else hideBar(p, s);
        }
    }

    private void showBar(Player p, State s) {
        boolean full = s.charge >= 100;
        // client-side only: real XP is never touched
        p.sendExperienceChange((float) Math.min(0.999, s.charge / 100), (int) s.charge);
        s.barShown = true;
        int filled = (int) (s.charge / 5);
        p.sendActionBar(Component.text("|".repeat(filled), TextColor.color(full ? 0x00FFFF : 0x0A2A8C))
                .append(Component.text("|".repeat(20 - filled), NamedTextColor.DARK_GRAY))
                .append(Component.text(full ? "  /tideult READY" : "", NamedTextColor.AQUA)));
        if (full && getConfig().getBoolean("screen-edges")) {
            p.showTitle(Title.title(
                    Component.text("\uE000").font(Key.key("sendicate", "overlay"))
                            .shadowColor(ShadowColor.none()),
                    Component.empty(),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(800), Duration.ZERO)));
        }
    }

    private void hideBar(Player p, State s) {
        if (!s.barShown) return;
        s.barShown = false;
        p.sendExperienceChange(p.getExp(), p.getLevel());
    }

    private void tickUltimate(Player p, State s) {
        // 7 minutes while you stay in; the first time you get out, max 5 minutes left
        if (!s.leftWater && !p.isInWater()) {
            s.leftWater = true;
            s.ultTicks = Math.min(s.ultTicks, 5 * 60 * 20);
        }
        s.ultTicks = Math.max(0, s.ultTicks - 10);
        if (s.ultTicks == 0) {
            removeGlow(p, s);
            p.sendActionBar(Component.text("Ultimate ended", NamedTextColor.BLUE));
            return;
        }
        effect(p, PotionEffectType.SPEED, 2);
        effect(p, PotionEffectType.STRENGTH, 2);
        effect(p, PotionEffectType.FIRE_RESISTANCE, 1);
        applyGlow(p, s);
        long sec = s.ultTicks / 20;
        p.sendActionBar(Component.text("ULTIMATE " + sec / 60 + ":" + String.format("%02d", sec % 60),
                NamedTextColor.AQUA));
    }

    private void applyGlow(Player p, State s) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team t = board.getTeam("sm_ult");
        if (t == null) t = board.registerNewTeam("sm_ult");
        t.color(NamedTextColor.BLUE);
        if (!t.hasEntry(p.getName())) {
            Team old = board.getEntryTeam(p.getName());
            s.oldTeam = old == null ? null : old.getName();
            t.addEntry(p.getName());
        }
        p.setGlowing(true);
    }

    private void removeGlow(Player p, State s) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team t = board.getTeam("sm_ult");
        if (t == null || !t.hasEntry(p.getName())) return;
        t.removeEntry(p.getName());
        if (s.oldTeam != null && board.getTeam(s.oldTeam) != null)
            board.getTeam(s.oldTeam).addEntry(p.getName());
        p.setGlowing(false);
    }

    private void setExtraHealth(Player p, boolean on) {
        AttributeInstance hp = p.getAttribute(Attribute.MAX_HEALTH);
        if (hp == null) return;
        boolean has = hp.getModifier(healthKey) != null;
        if (on && !has) hp.addModifier(new AttributeModifier(healthKey, 20,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
        if (!on && has) {
            hp.removeModifier(healthKey);
            if (p.getHealth() > hp.getValue()) p.setHealth(hp.getValue());
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        State s = state(e.getEntity());
        removeGlow(e.getEntity(), s);
        hideBar(e.getEntity(), s);
        s.charge = 0;
        s.ultTicks = 0;
        s.underwaterTicks = 0;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        removeGlow(e.getPlayer(), state(e.getPlayer()));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        e.getPlayer().discoverRecipes(List.of(new NamespacedKey(this, TWILIGHT),
                new NamespacedKey(this, TIDE), new NamespacedKey(this, SHARUR)));
    }

    // ---------------- no Lunge ----------------

    @EventHandler
    public void onEnchant(EnchantItemEvent e) {
        if (lunge != null) e.getEnchantsToAdd().remove(lunge);
    }

    @EventHandler
    public void onAnvil(PrepareAnvilEvent e) {
        if (hasLunge(e.getResult())) e.setResult(null);
    }

    private boolean hasLunge(ItemStack i) {
        if (lunge == null || i == null || i.isEmpty()) return false;
        if (i.containsEnchantment(lunge)) return true;
        return i.getItemMeta() instanceof EnchantmentStorageMeta b && b.hasStoredEnchant(lunge);
    }

    // catch-all for loot, trades, fishing, mob drops and commands
    private void stripLunge(Player p) {
        for (ItemStack i : p.getInventory().getContents()) {
            if (!hasLunge(i)) continue;
            i.removeEnchantment(lunge);
            if (i.getItemMeta() instanceof EnchantmentStorageMeta b) {
                b.removeStoredEnchant(lunge);
                i.setItemMeta(b);
                if (!b.hasStoredEnchants()) i.setAmount(0);
            }
        }
    }

    // ---------------- commands ----------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        if (cmd.getName().equalsIgnoreCase("smgive")) {
            if (args.length == 1 && args[0].equals("reset")) {
                crafted.clear();
                saveCrafted();
                p.sendMessage(Component.text("Craft limit reset: 3/3 available.", NamedTextColor.GREEN));
                return true;
            }
            if (args.length != 1 || !List.of(TWILIGHT, TIDE, SHARUR).contains(args[0])) return false;
            p.getInventory().addItem(createMace(args[0]));
            return true;
        }
        State s = state(p);
        if (s.charge < 100 || !TIDE.equals(maceId(p.getInventory().getItemInMainHand()))) {
            p.sendMessage(Component.text("You need a full bar and Tidebreaker in your hand.", NamedTextColor.RED));
            return true;
        }
        hideBar(p, s);
        p.clearTitle();
        s.charge = 0;
        s.ultTicks = 7 * 60 * 20;
        s.leftWater = false;
        applyGlow(p, s);
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_TRIDENT_THUNDER, 1f, 1.2f);
        return true;
    }
}
