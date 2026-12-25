package colorgui;

import com.mojang.logging.LogUtils;
import java.io.Reader;
import java.time.LocalDate;
import java.time.Month;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.DispenserScreen;
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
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
    private String clickedBlock = "";
    private long clickedAt;

    public ColorGui(IEventBus modBus) {
        modBus.addListener(this::registerReload);
        NeoForge.EVENT_BUS.addListener(this::onRightClick);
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

    private void onRightClick(PlayerInteractEvent.RightClickBlock event) {
        // In single player the event also fires for the server's copy of the player.
        if (event.getEntity() != Minecraft.getInstance().player) {
            return;
        }
        clickedBlock = BuiltInRegistries.BLOCK.getKey(event.getLevel().getBlockState(event.getPos()).getBlock()).getPath();
        clickedAt = System.currentTimeMillis();
    }

    private void onScreenOpening(ScreenEvent.Opening event) {
        Screen screen = event.getNewScreen();
        String vanilla;
        boolean large = false;
        if (screen instanceof ShulkerBoxScreen) {
            vanilla = "minecraft:textures/gui/container/shulker_box.png";
        } else if (screen instanceof ContainerScreen chest) {
            vanilla = "minecraft:textures/gui/container/generic_54.png";
            large = chest.getMenu().getRowCount() == 6;
        } else if (screen instanceof DispenserScreen) {
            vanilla = "minecraft:textures/gui/container/dispenser.png";
        } else {
            return;
        }

        boolean fresh = System.currentTimeMillis() - clickedAt < CLICK_LIFETIME_MS;
        String block = fresh && belongs(clickedBlock, screen) ? clickedBlock : "";
        clickedBlock = "";
        String replacement = rules.find(new GuiRules.Target(block, vanilla, large, isChristmas()));
        show(vanilla, replacement == null ? vanilla : replacement);
    }

    private static boolean belongs(String block, Screen screen) {
        if (screen instanceof ShulkerBoxScreen) return block.endsWith("shulker_box");
        if (screen instanceof DispenserScreen) return block.equals("dispenser") || block.equals("dropper");
        return block.endsWith("chest") || block.equals("barrel");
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
