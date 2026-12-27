package ru.risingwater;
import org.bukkit.*; import org.bukkit.configuration.file.YamlConfiguration; import org.bukkit.persistence.PersistentDataType; import org.bukkit.event.block.BlockFromToEvent; import org.bukkit.event.world.ChunkUnloadEvent; import java.io.File; import java.io.IOException; import org.bukkit.block.Block; import org.bukkit.command.*; import org.bukkit.configuration.ConfigurationSection; import org.bukkit.entity.Player; import org.bukkit.event.*; import org.bukkit.event.inventory.*; import org.bukkit.event.player.PlayerInteractEvent; import org.bukkit.event.world.ChunkLoadEvent; import org.bukkit.inventory.*; import org.bukkit.inventory.meta.ItemMeta; import org.bukkit.enchantments.Enchantment; import org.bukkit.plugin.java.JavaPlugin; import org.bukkit.scheduler.BukkitTask; import org.bukkit.event.block.Action; import java.util.*;
public final class RisingWaterPlugin extends JavaPlugin implements Listener {
 private final Map<Integer,Product> products=new HashMap<>(); private final Map<String,Currency> currencies=new HashMap<>(); private String menuTitle;
 private final Queue<ChunkKey> queue=new ArrayDeque<>(); private final Set<ChunkKey> queued=new HashSet<>(); private World world; private int startY,daysPerLevel,chunksPerTick,lastTargetY=Integer.MIN_VALUE,manualOffset=0; private BukkitTask worker; private int cleanId, cleanTop;
 // Вода, поставленная плагином: хранится в самом чанке
 private final Map<Long,Set<Integer>> placed=new HashMap<>(); private final Set<Long> dirty=new HashSet<>(); private NamespacedKey placedKey; private int saveTimer=0;
 @Override public void onEnable(){saveDefaultConfig();updateConfig();loadShop();world=Bukkit.getWorld(getConfig().getString("world-name","world"));if(world==null){getLogger().severe("World not found; disabled.");Bukkit.getPluginManager().disablePlugin(this);return;}startY=Math.max(world.getMinHeight()+1,Math.min(getConfig().getInt("start-water-y",-63),world.getMaxHeight()-1));daysPerLevel=Math.max(1,getConfig().getInt("days-per-level",5));chunksPerTick=Math.max(1,getConfig().getInt("chunks-per-tick",1));world.getWorldBorder().setCenter(getConfig().getDouble("world-border-center-x",0),getConfig().getDouble("world-border-center-z",0));world.getWorldBorder().setSize(getConfig().getDouble("world-border-size",20000));placedKey=new NamespacedKey(this,"placed");YamlConfiguration saved=YamlConfiguration.loadConfiguration(new File(getDataFolder(),"data.yml"));manualOffset=saved.getInt("manual-offset",0);cleanId=saved.getInt("clean-id",0);cleanTop=saved.getInt("clean-top",0);getLogger().info("RisingWaterTrader 1.3.0 started");Bukkit.getPluginManager().registerEvents(this,this);for(Chunk c:world.getLoadedChunks())enqueue(c);lastTargetY=calculateTargetY();worker=Bukkit.getScheduler().runTaskTimer(this,this::tick,1L,1L);}
 @Override public void onDisable(){if(worker!=null)worker.cancel();saveDirty();queue.clear();queued.clear();}
 @EventHandler public void onChunkLoad(ChunkLoadEvent e){if(e.getWorld().equals(world))enqueue(e.getChunk());}
 @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){String cmd=command.getName().toLowerCase();if(cmd.equals("waterreset")){manualOffset=(int)-(Math.max(0L,world.getFullTime()/24000L)/daysPerLevel);applyNewLevel();sender.sendMessage("§bВода сбрасывается до начального уровня Y="+lastTargetY);return true;}if(cmd.equals("waterclean")){if(args.length!=2||!args[1].equalsIgnoreCase("confirm")){sender.sendMessage("§cУдалит ВСЮ воду выше начального уровня до высоты Y (кроме океанов, рек, болот и пляжей).");sender.sendMessage("§cИспользование: /waterclean <Y> confirm");return true;}try{cleanTop=Math.min(Integer.parseInt(args[0]),world.getMaxHeight()-1);}catch(Exception ex){sender.sendMessage("§cУкажи высоту числом.");return true;}cleanId++;applyNewLevel();sender.sendMessage("§bОчистка старой воды до Y="+cleanTop+" началась.");return true;}if(cmd.equals("waterup")||cmd.equals("waterdown")){if(args.length!=1){sender.sendMessage("§cИспользование: /"+cmd+" <количество блоков>");return true;}int n;try{n=Integer.parseInt(args[0]);}catch(Exception ex){sender.sendMessage("§cУкажи число блоков.");return true;}if(n<1||n>10000){sender.sendMessage("§cКоличество должно быть от 1 до 10000.");return true;}manualOffset+=cmd.equals("waterup")?n:-n;applyNewLevel();sender.sendMessage("§bУровень воды изменён: Y="+lastTargetY);return true;}if(!(sender instanceof Player p)){sender.sendMessage("§cТолько игрок.");return true;}openMenu(p);p.playSound(p.getLocation(),Sound.BLOCK_AMETHYST_BLOCK_CHIME,1f,1f);p.playSound(p.getLocation(),Sound.BLOCK_AMETHYST_CLUSTER_PLACE,1f,1.2f);return true;}
    private void loadShop() {
        menuTitle = color(getConfig().getString("menu-title", "§6§lТорговец"));
        products.clear();
        currencies.clear();

        ConfigurationSection currencySection = getConfig().getConfigurationSection("currencies");
        if (currencySection != null) {
            for (String key : currencySection.getKeys(false)) {
                ConfigurationSection section = currencySection.getConfigurationSection(key);
                if (section == null) continue;
                Material material = Material.matchMaterial(section.getString("material", ""));
                if (material == null || !material.isItem()) {
                    getLogger().warning("Unknown currency material for " + key);
                    continue;
                }
                currencies.put(key, new Currency(
                        section.getInt("slot"), material,
                        color(section.getString("name", material.name()))));
            }
        }

        for (Map<?, ?> raw : getConfig().getMapList("products")) {
            try {
                int slot = ((Number) raw.get("slot")).intValue();
                String currencyKey = String.valueOf(raw.get("currency"));
                Currency currency = currencies.get(currencyKey);
                Material reward = Material.matchMaterial(String.valueOf(raw.get("material")));
                int cost = ((Number) raw.get("cost")).intValue();
                int amount = ((Number) raw.get("amount")).intValue();
                if (currency == null || reward == null || !reward.isItem() || cost < 1 || amount < 1
                        || slot < 0 || slot >= 54 || amount > reward.getMaxStackSize()) {
                    getLogger().warning("Skipped invalid product at slot " + slot);
                    continue;
                }
                Object configuredName = raw.containsKey("name") ? raw.get("name") : reward.name();
                String name = color(String.valueOf(configuredName));
                List<String> lore = new ArrayList<>();
                Object loreObject = raw.get("lore");
                if (loreObject instanceof List<?> list) {
                    for (Object line : list) lore.add(color(String.valueOf(line)));
                }
                boolean enchanted = raw.containsKey("enchanted") && Boolean.parseBoolean(String.valueOf(raw.get("enchanted")));
                products.put(slot, new Product(slot, currencyKey, cost, reward, amount, name, lore, enchanted));
            } catch (Exception ex) {
                getLogger().warning("Skipped invalid product entry: " + ex.getMessage());
            }
        }
    }

    private static final String LINE = "§8§m                              ";

    private void openMenu(Player player) {
        Inventory inventory = Bukkit.createInventory(new Menu(), 54, menuTitle);
        ItemStack dark = named(Material.BLACK_STAINED_GLASS_PANE, "§8 ", List.of());
        ItemStack accent = named(Material.PURPLE_STAINED_GLASS_PANE, "§8 ", List.of());
        for (int i = 0; i < 54; i++) inventory.setItem(i, i % 9 == 0 || i % 9 == 8 ? accent : dark);

        for (Currency currency : currencies.values()) {
            inventory.setItem(currency.slot(), named(currency.material(), "§l✦ " + currency.name(), List.of(
                    LINE,
                    "§7Товары в этом столбце",
                    "§7покупаются за этот ресурс",
                    "§7У вас: §f" + count(player, currency.material()) + " шт.",
                    LINE)));
        }

        for (Product product : products.values()) {
            Currency currency = currencies.get(product.currencyKey());
            boolean enough = count(player, currency.material()) >= product.cost();
            List<String> lore = new ArrayList<>();
            lore.add(LINE);
            lore.addAll(product.lore());
            lore.add("§7Количество: §f" + product.amount() + " шт.");
            lore.add("§7Цена: " + currency.name().replace(" для покупки снизу", "") + " §f— " + product.cost() + " шт.");
            lore.add(enough ? "§a✔ Ресурсов хватает" : "§c✘ Ресурсов не хватает");
            lore.add(LINE);
            lore.add("§e▶ Нажмите, чтобы купить");
            ItemStack item = named(product.material(), "§l✦ " + product.name(), lore, product.amount());
            ItemMeta meta = item.getItemMeta();
            meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ATTRIBUTES);
            if (product.enchanted()) meta.setEnchantmentGlintOverride(true);
            item.setItemMeta(meta);
            inventory.setItem(product.slot(), item);
        }
        player.openInventory(inventory);
    }

    private static final class Menu implements InventoryHolder {
        @Override public Inventory getInventory() { return null; }
    }

    private void updateConfig() {
        if (getConfig().getInt("config-version", 0) >= 3) return;
        File file = new File(getDataFolder(), "config.yml");
        File old = new File(getDataFolder(), "config-old-" + System.currentTimeMillis() + ".yml");
        if (file.renameTo(old)) {
            saveDefaultConfig();
            reloadConfig();
            getLogger().info("Config updated, old one saved as " + old.getName());
        }
    }

    private void cleanOld(Chunk chunk, int targetY) {
        NamespacedKey key = new NamespacedKey(this, "cleaned");
        Integer done = chunk.getPersistentDataContainer().get(key, PersistentDataType.INTEGER);
        if (cleanId == 0 || (done != null && done >= cleanId)) return;
        int from = Math.max(targetY, startY) + 1;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = from; y <= cleanTop; y++) {
                    Block block = chunk.getBlock(x, y, z);
                    if (block.getType() != Material.WATER && block.getType() != Material.BUBBLE_COLUMN) continue;
                    String biome = block.getBiome().getKey().getKey();
                    if (biome.contains("ocean") || biome.contains("river") || biome.contains("swamp") || biome.contains("beach")) continue;
                    block.setType(Material.AIR, false);
                }
            }
        }
        chunk.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, cleanId);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!isTraderMenu(event.getView().getTopInventory())) return;
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) return;

        Product product = products.get(event.getRawSlot());
        if (product == null) return;
        Currency currency = currencies.get(product.currencyKey());
        if (currency == null) return;

        if (count(player, currency.material()) < product.cost()) {
            player.sendMessage(color(getConfig().getString("messages.no-money", "§cНедостаточно ресурсов!")));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }
        // Жетоны воды выдаются с названием и описанием, иначе они не срабатывают
        ItemStack reward = product.enchanted()
                ? named(product.material(), product.name(), product.lore(), product.amount())
                : new ItemStack(product.material(), product.amount());
        if (!hasRoom(player, reward)) {
            player.sendMessage(color(getConfig().getString("messages.no-space", "§cНет места в инвентаре!")));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }

        remove(player, currency.material(), product.cost());
        if (product.enchanted()) {
            ItemMeta meta = reward.getItemMeta();
            int step = product.material() == Material.TURTLE_SCUTE ? 1 : -1;
            meta.getPersistentDataContainer().set(new NamespacedKey(this, "token"), PersistentDataType.INTEGER, step);
            meta.setEnchantmentGlintOverride(true);
            reward.setItemMeta(meta);
        }
        player.getInventory().addItem(reward);
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.6f);
        player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.5f);
        String message = getConfig().getString("messages.bought", "§aПокупка успешна: §f%item%");
        player.sendMessage(color(message.replace("%item%", product.name())));
        openMenu(player);
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (isTraderMenu(event.getView().getTopInventory())) event.setCancelled(true);
    }

    private boolean isTraderMenu(Inventory inventory) {
        return inventory != null && inventory.getHolder() instanceof Menu;
    }

    private int count(Player player, Material material) {
        int total = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item != null && item.getType() == material) total += item.getAmount();
        }
        return total;
    }

    private void remove(Player player, Material material, int amount) {
        int left = amount;
        for (int slot = 0; slot < player.getInventory().getStorageContents().length && left > 0; slot++) {
            ItemStack item = player.getInventory().getItem(slot);
            if (item == null || item.getType() != material) continue;
            int take = Math.min(left, item.getAmount());
            item.setAmount(item.getAmount() - take);
            if (item.getAmount() <= 0) player.getInventory().setItem(slot, null);
            left -= take;
        }
    }

    private boolean hasRoom(Player player, ItemStack reward) {
        Inventory test = Bukkit.createInventory(null, 36);
        test.setStorageContents(player.getInventory().getStorageContents());
        return test.addItem(reward).isEmpty();
    }

    private ItemStack named(Material material, String name, List<String> lore) {
        return named(material, name, lore, 1);
    }

    private ItemStack named(Material material, String name, List<String> lore, int amount) {
        ItemStack item = new ItemStack(material, amount);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (!lore.isEmpty()) meta.setLore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private record Currency(int slot, Material material, String name) {}
    private record Product(int slot, String currencyKey, int cost, Material material,
                           int amount, String name, List<String> lore, boolean enchanted) {}
    private void tick() {
        if (++saveTimer >= 100) { saveTimer = 0; saveDirty(); }
        int targetY = calculateTargetY();
        if (targetY != lastTargetY) {
            lastTargetY = targetY;
            for (Chunk chunk : world.getLoadedChunks()) enqueue(chunk);
            if (getConfig().getBoolean("announce-level-change", true)) {
                Bukkit.broadcastMessage("§b§lRising Water §7» §fУровень воды поднялся до §bY=" + targetY);
            }
            getLogger().info("Water level advanced to Y=" + targetY + ". Queued loaded chunks.");
        }

        for (int i = 0; i < chunksPerTick && !queue.isEmpty(); i++) {
            ChunkKey key = queue.poll();
            queued.remove(key);
            if (key.worldId.equals(world.getUID()) && world.isChunkLoaded(key.x, key.z)) {
                applyWater(world.getChunkAt(key.x, key.z), lastTargetY);
            }
        }
    }

    private int calculateTargetY() {
        // fullTime counts total world ticks; 24,000 ticks = one Minecraft day.
        long gameDays = Math.max(0L, world.getFullTime() / 24000L);
        long rises = gameDays / daysPerLevel;
        long y = (long) startY + rises + manualOffset;
        return (int) Math.min(y, world.getMaxHeight() - 1L);
    }

    private void enqueue(Chunk chunk) {
        if (!insideBorder(chunk)) return;
        ChunkKey key = new ChunkKey(world.getUID(), chunk.getX(), chunk.getZ());
        if (queued.add(key)) queue.offer(key);
    }

    private boolean insideBorder(Chunk chunk) {
        double size = world.getWorldBorder().getSize();
        double half = size / 2.0;
        double cx = world.getWorldBorder().getCenter().getX();
        double cz = world.getWorldBorder().getCenter().getZ();
        int minX = chunk.getX() << 4;
        int minZ = chunk.getZ() << 4;
        int maxX = minX + 15;
        int maxZ = minZ + 15;
        return maxX + 0.5 >= cx - half && minX + 0.5 <= cx + half
                && maxZ + 0.5 >= cz - half && minZ + 0.5 <= cz + half;
    }

    private void applyWater(Chunk chunk, int targetY) {
        cleanOld(chunk, targetY);
        removeAbove(chunk, targetY);
        Set<Integer> mine = placedIn(chunk);
        int minY = world.getMinHeight() + 1;
        int topY = Math.min(targetY, world.getMaxHeight() - 1);
        if (topY < minY) return;

        double half = world.getWorldBorder().getSize() / 2.0;
        double cx = world.getWorldBorder().getCenter().getX();
        double cz = world.getWorldBorder().getCenter().getZ();
        double minBorderX = cx - half;
        double maxBorderX = cx + half;
        double minBorderZ = cz - half;
        double maxBorderZ = cz + half;

        int baseX = chunk.getX() << 4;
        int baseZ = chunk.getZ() << 4;
        for (int x = 0; x < 16; x++) {
            int blockX = baseX + x;
            double blockCenterX = blockX + 0.5;
            if (blockCenterX < minBorderX || blockCenterX >= maxBorderX) continue;
            for (int z = 0; z < 16; z++) {
                int blockZ = baseZ + z;
                double blockCenterZ = blockZ + 0.5;
                if (blockCenterZ < minBorderZ || blockCenterZ >= maxBorderZ) continue;
                for (int y = minY; y <= topY; y++) {
                    Block block = chunk.getBlock(x, y, z);
                    // Only fill air. Solid blocks, plants, chests, ores, existing liquids, etc. are not replaced.
                    if (block.isEmpty()) {
                        block.setType(Material.WATER, false);
                        mine.add(code(block));
                        dirty.add(chunk.getChunkKey());
                    }
                }
            }
        }
    }


    private void applyNewLevel() {
        lastTargetY = calculateTargetY();
        for (Chunk c : world.getLoadedChunks()) enqueue(c);
        YamlConfiguration data = new YamlConfiguration();
        data.set("manual-offset", manualOffset);
        data.set("clean-id", cleanId);
        data.set("clean-top", cleanTop);
        try {
            data.save(new File(getDataFolder(), "data.yml"));
        } catch (IOException ex) {
            getLogger().warning("Cannot save data.yml: " + ex.getMessage());
        }
    }

    private int code(Block b) {
        return ((b.getY() + 2048) << 8) | ((b.getX() & 15) << 4) | (b.getZ() & 15);
    }

    private Set<Integer> placedIn(Chunk chunk) {
        return placed.computeIfAbsent(chunk.getChunkKey(), key -> {
            Set<Integer> set = new HashSet<>();
            int[] saved = chunk.getPersistentDataContainer().get(placedKey, PersistentDataType.INTEGER_ARRAY);
            if (saved != null) for (int value : saved) set.add(value);
            return set;
        });
    }

    private void save(Chunk chunk) {
        if (!dirty.remove(chunk.getChunkKey())) return;
        int[] values = placedIn(chunk).stream().mapToInt(Integer::intValue).toArray();
        chunk.getPersistentDataContainer().set(placedKey, PersistentDataType.INTEGER_ARRAY, values);
    }

    private void saveDirty() {
        for (long key : new ArrayList<>(dirty)) {
            int x = (int) key, z = (int) (key >> 32);
            if (world.isChunkLoaded(x, z)) save(world.getChunkAt(x, z));
        }
    }

    private void removeAbove(Chunk chunk, int targetY) {
        Iterator<Integer> it = placedIn(chunk).iterator();
        while (it.hasNext()) {
            int value = it.next();
            int y = (value >> 8) - 2048;
            if (y <= targetY) continue;
            Block block = chunk.getBlock((value >> 4) & 15, y, value & 15);
            if (block.getType() == Material.WATER) block.setType(Material.AIR, false);
            it.remove();
            dirty.add(chunk.getChunkKey());
        }
        save(chunk);
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        if (!e.getWorld().equals(world)) return;
        save(e.getChunk());
        placed.remove(e.getChunk().getChunkKey());
    }

    // Растекание нашей воды тоже запоминаем, чтобы потом убрать
    @EventHandler(ignoreCancelled = true)
    public void onWaterFlow(BlockFromToEvent e) {
        Block from = e.getBlock();
        if (!from.getWorld().equals(world) || from.getType() != Material.WATER) return;
        if (!placedIn(from.getChunk()).contains(code(from))) return;
        if (from.getY() > lastTargetY) {
            e.setCancelled(true);
            return;
        }
        Block to = e.getToBlock();
        if (to.getType() == Material.WATER || !world.isChunkLoaded(to.getX() >> 4, to.getZ() >> 4)) return;
        placedIn(to.getChunk()).add(code(to));
        dirty.add(to.getChunk().getChunkKey());
    }

    @EventHandler
    public void onWaterTokenUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = e.getItem();
        if (item == null || !item.hasItemMeta()) return;
        Integer step = item.getItemMeta().getPersistentDataContainer()
                .get(new NamespacedKey(this, "token"), PersistentDataType.INTEGER);
        if (step == null) return;
        e.setCancelled(true);
        manualOffset += step;
        applyNewLevel();
        item.setAmount(item.getAmount() - 1);
        Bukkit.broadcastMessage("§b" + e.getPlayer().getName() + (step > 0 ? " поднял" : " опустил")
                + " уровень воды на 1. Сейчас Y=" + lastTargetY);
    }

 private record ChunkKey(UUID worldId,int x,int z){}
}
