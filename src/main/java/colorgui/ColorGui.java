package colorgui;

import com.mojang.logging.LogUtils;
import java.io.Reader;
import java.time.LocalDate;
import java.time.Month;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.DispenserScreen;
import net.minecraft.client.gui.screens.inventory.LecternScreen;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.slf4j.Logger;

@Mod(value = ColorGui.MOD_ID, dist = Dist.CLIENT)
public final class ColorGui {
    public static final String MOD_ID = "colorgui";
    private static final Logger LOGGER = LogUtils.getLogger();
    /** A screen that opens later than this after a click does not belong to that click. */
    private static final long CLICK_LIFETIME_MS = 5000;

    private GuiRules rules = new GuiRules();
    /** Vanilla texture id to the texture that is loaded in its place now. */
    private final Map<String, String> loaded = new HashMap<>();
    /** The texture chosen for each open screen, for when the player comes back to it from another one. */
    private final Map<Screen, String> chosen = new WeakHashMap<>();
    /** Id of the block, entity or shulker box item that was clicked last. */
    private String clicked = "";
    private String clickedProfession = "";
    private long clickedAt;

    public ColorGui(IEventBus modBus) {
        modBus.addListener(this::registerReload);
        NeoForge.EVENT_BUS.addListener(this::onClickBlock);
        NeoForge.EVENT_BUS.addListener(this::onClickEntity);
        NeoForge.EVENT_BUS.addListener(this::onClickItem);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, this::onClickInScreen);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::onScreenOpening);
    }

    private void registerReload(AddClientReloadListenersEvent event) {
        ResourceManagerReloadListener listener = this::readPacks;
        event.addListener(Identifier.fromNamespaceAndPath(MOD_ID, "rules"), listener);
    }

    private void readPacks(ResourceManager resources) {
        GuiRules fresh = new GuiRules();
        Predicate<String> exists = id -> {
            Identifier parsed = Identifier.tryParse(id);
            return parsed != null && resources.getResource(parsed).isPresent();
        };
        read(resources, "optifine/gui", ".properties", (file, reader) -> fresh.readProperties(file, reader, exists));
        read(resources, "gui", ".ini", (file, reader) -> {
            if (file.startsWith("optigui:")) fresh.readIni(file, reader, exists);
        });
        rules = fresh;
        LOGGER.info("Color GUI: {} container texture rules loaded", fresh.size());
    }

    private interface RuleReader {
        void read(String file, Reader reader) throws Exception;
    }

    private static void read(ResourceManager resources, String folder, String extension, RuleReader target) {
        Map<Identifier, Resource> files = resources.listResources(folder, id -> id.getPath().endsWith(extension));
        files.forEach((id, resource) -> {
            try (Reader reader = resource.openAsReader()) {
                target.read(id.toString(), reader);
            } catch (Exception e) {
                LOGGER.warn("Color GUI: cannot read {}", id, e);
            }
        });
    }

    private void remember(String id, String profession) {
        clicked = id;
        clickedProfession = profession;
        clickedAt = System.currentTimeMillis();
    }

    /** In single player these events also fire for the server's copy of the player. */
    private static boolean isMe(PlayerInteractEvent event) {
        return event.getEntity() == Minecraft.getInstance().player;
    }

    private void onClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (isMe(event)) {
            remember(BuiltInRegistries.BLOCK.getKey(event.getLevel().getBlockState(event.getPos()).getBlock()).getPath(), "");
        }
    }

    private void onClickEntity(PlayerInteractEvent.EntityInteract event) {
        if (!isMe(event)) {
            return;
        }
        Entity target = event.getTarget();
        String id = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).getPath();
        String profession = target instanceof Villager villager
                ? BuiltInRegistries.VILLAGER_PROFESSION.getKey(villager.getVillagerData().profession().value()).getPath()
                : "";
        // Packs use one name for the boats of all wood types.
        remember(id.endsWith("_chest_boat") || id.endsWith("_chest_raft") ? "chest_boat" : id, profession);
    }

    /** For mods that open a shulker box from the hand. */
    private void onClickItem(PlayerInteractEvent.RightClickItem event) {
        if (isMe(event)) {
            rememberShulker(event.getItemStack());
        }
    }

    /** For mods that open a shulker box with a click in an inventory. */
    private void onClickInScreen(ScreenEvent.MouseButtonPressed.Pre event) {
        rememberHovered(event.getScreen());
    }

    private void rememberHovered(Screen screen) {
        if (screen instanceof AbstractContainerScreen<?> container) {
            Slot slot = container.getHoveredSlot();
            if (slot != null) rememberShulker(slot.getItem());
        }
    }

    private void rememberShulker(ItemStack stack) {
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        if (id.endsWith("shulker_box")) remember(id, "");
    }

    private void onScreenOpening(ScreenEvent.Opening event) {
        Screen screen = event.getNewScreen();
        if (screen == null) {
            return;
        }
        String vanilla = vanillaTexture(screen);
        // Another screen may draw a texture that was replaced for the previous one.
        for (String id : List.copyOf(loaded.keySet())) {
            if (!id.equals(vanilla)) show(id, id);
        }
        if (vanilla != null) {
            show(vanilla, chosen.computeIfAbsent(screen, s -> choose(s, vanilla, event.getCurrentScreen())));
        }
    }

    private static String vanillaTexture(Screen screen) {
        String name;
        if (screen instanceof ShulkerBoxScreen) name = "container/shulker_box";
        else if (screen instanceof ContainerScreen) name = "container/generic_54";
        else if (screen instanceof DispenserScreen) name = "container/dispenser";
        else if (screen instanceof MerchantScreen) name = "container/villager";
        else if (screen instanceof LecternScreen) name = "book";
        else return null;
        return "minecraft:textures/gui/" + name + ".png";
    }

    private String choose(Screen screen, String vanilla, Screen previous) {
        // A mod may open the shulker box under the cursor with a key, without a click.
        if (screen instanceof ShulkerBoxScreen && previous != null) rememberHovered(previous);

        boolean fresh = System.currentTimeMillis() - clickedAt < CLICK_LIFETIME_MS;
        String id = fresh && belongs(clicked, screen) ? clicked : "";
        String profession = id.isEmpty() ? "" : clickedProfession;
        clicked = "";
        boolean large = screen instanceof ContainerScreen chest && chest.getMenu().getRowCount() == 6;
        // The game's own titles are translatable, a name given on an anvil is plain text.
        String name = screen.getTitle().getContents() instanceof TranslatableContents ? "" : screen.getTitle().getString();
        String found = rules.find(new GuiRules.Target(id, vanilla, large, isChristmas(), name, profession));
        return found == null ? vanilla : found;
    }

    private static boolean belongs(String id, Screen screen) {
        if (screen instanceof ShulkerBoxScreen) return id.endsWith("shulker_box");
        if (screen instanceof DispenserScreen) return id.equals("dispenser") || id.equals("dropper");
        if (screen instanceof MerchantScreen) return id.equals("villager") || id.equals("wandering_trader");
        if (screen instanceof LecternScreen) return id.equals("lectern");
        return id.endsWith("chest") || id.equals("chest_boat") || id.equals("barrel");
    }

    /** Loads the wanted image under the vanilla texture id, so the vanilla screen draws it by itself. */
    private void show(String vanilla, String wanted) {
        if (loaded.getOrDefault(vanilla, vanilla).equals(wanted)) {
            return;
        }
        Minecraft.getInstance().getTextureManager()
                .registerAndLoad(Identifier.parse(vanilla), new SimpleTexture(Identifier.parse(wanted)));
        loaded.put(vanilla, wanted);
    }

    private static boolean isChristmas() {
        LocalDate today = LocalDate.now();
        return today.getMonth() == Month.DECEMBER && today.getDayOfMonth() >= 24 && today.getDayOfMonth() <= 26;
    }
}
