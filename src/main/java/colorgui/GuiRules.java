package colorgui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;

/** Reads the container rules of a resource pack. Has no Minecraft code, so it can be tested alone. */
final class GuiRules {
    /**
     * What the player opened. {@code block} is the id of the block or entity, {@code vanilla} the texture the game
     * would use, {@code name} the custom name or an empty string, {@code profession} the job of a villager.
     */
    record Target(String block, String vanilla, boolean large, boolean christmas, String name, String profession) {
        String container() {
            if (block.endsWith("shulker_box")) return "shulker_box";
            return switch (block) {
                case "chest", "trapped_chest", "ender_chest" -> "chest";
                case "dispenser", "dropper" -> "dispenser";
                case "villager", "wandering_trader" -> "villager";
                default -> block;
            };
        }

        /** Dye color of a shulker box, or an empty string for the undyed one. */
        String color() {
            return block.endsWith("_shulker_box") ? block.substring(0, block.length() - "_shulker_box".length()) : "";
        }
    }

    private record Rule(Predicate<Target> matches, int conditions, String replacement) {}

    private static final String GUI = "minecraft:textures/gui/";
    /** Conditions that this mod cannot check. A rule that uses one is left out, not guessed. */
    private static final Set<String> UNSUPPORTED = Set.of("biomes", "heights", "levels");
    /** Every key that an OptiGUI section may have here. */
    private static final Set<String> INI_KEYS = Set.of("replacement", "interaction.texture", "load.priority", "name",
            "chest.large", "villager.professions");

    private final List<Rule> rules = new ArrayList<>();

    int size() {
        return rules.size();
    }

    /** The replacement texture for the target, or null to keep the usual one. The most specific rule wins. */
    String find(Target target) {
        Rule best = null;
        for (Rule rule : rules) {
            if ((best == null || rule.conditions > best.conditions) && rule.matches.test(target)) best = rule;
        }
        return best == null ? null : best.replacement;
    }

    /** OptiFine format: assets/minecraft/optifine/gui/container/**.properties */
    void readProperties(String file, Reader reader, Predicate<String> exists) throws IOException {
        Properties p = new Properties();
        p.load(reader);
        String container = p.getProperty("container", "").trim().toLowerCase(Locale.ROOT);
        if (container.isEmpty() || UNSUPPORTED.stream().anyMatch(p::containsKey)) return;

        Predicate<Target> match = t -> t.container().equals(container);
        int conditions = 0;
        String colors = p.getProperty("colors");
        if (colors != null) {
            List<String> list = Arrays.asList(colors.trim().toLowerCase(Locale.ROOT).split("[\\s,]+"));
            match = match.and(t -> list.contains(t.color()));
            conditions++;
        }
        for (String key : List.of("large", "trapped", "ender", "christmas")) {
            String value = p.getProperty(key);
            if (value == null) continue;
            boolean wanted = Boolean.parseBoolean(value.trim());
            match = match.and(t -> wanted == switch (key) {
                case "large" -> t.large();
                case "trapped" -> t.block().equals("trapped_chest");
                case "ender" -> t.block().equals("ender_chest");
                default -> t.christmas();
            });
            conditions++;
        }
        String name = p.getProperty("name");
        if (name != null) {
            if (isPattern(name)) return;
            match = match.and(t -> t.name().equals(name.trim()));
            conditions++;
        }
        String professions = p.getProperty("professions");
        if (professions != null) {
            if (professions.contains(":")) return;
            match = match.and(hasProfession(professions));
            conditions++;
        }
        String variants = p.getProperty("variants");
        if (container.equals("dispenser")) {
            List<String> list = Arrays.asList((variants == null ? "dispenser" : variants).trim().split("[\\s,]+"));
            match = match.and(t -> list.contains(t.block()));
            conditions++;
        }

        for (Map.Entry<Object, Object> entry : p.entrySet()) {
            String key = entry.getKey().toString();
            boolean main = key.equals("texture");
            if (!main && !key.startsWith("texture.")) continue;
            String found = resolve(file, entry.getValue().toString(), exists);
            if (found == null) continue;
            if (main) {
                rules.add(new Rule(match, conditions, found));
            } else {
                String vanilla = GUI + png(key.substring("texture.".length()));
                rules.add(new Rule(match.and(t -> t.vanilla().equals(vanilla)), conditions + 1, found));
            }
        }
    }

    /** OptiGUI format: assets/optigui/gui/**.ini. Sections name the blocks. */
    void readIni(String file, Reader reader, Predicate<String> exists) throws IOException {
        List<String> blocks = List.of();
        Properties section = new Properties();
        BufferedReader in = new BufferedReader(reader);
        for (String line; (line = in.readLine()) != null; ) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                addSection(file, blocks, section, exists);
                // "#single" and the like only tell apart sections for the same block.
                blocks = Arrays.stream(line.substring(1, line.length() - 1).split("[\\s,]+"))
                        .filter(b -> !b.startsWith("#"))
                        .map(b -> b.startsWith("minecraft:") ? b.substring("minecraft:".length()) : b).toList();
                section = new Properties();
            } else {
                int split = line.indexOf('=');
                if (split > 0) section.setProperty(line.substring(0, split).strip(), line.substring(split + 1).strip());
            }
        }
        addSection(file, blocks, section, exists);
    }

    private void addSection(String file, List<String> blocks, Properties p, Predicate<String> exists) {
        String replacement = p.getProperty("replacement");
        if (blocks.isEmpty() || replacement == null || !INI_KEYS.containsAll(p.keySet())) return;
        String found = resolve(file, replacement, exists);
        if (found == null) return;

        Predicate<Target> match = t -> blocks.contains(t.block());
        int conditions = 1;
        String texture = p.getProperty("interaction.texture");
        if (texture != null) {
            String only = texture.contains(":") ? texture : "minecraft:" + texture;
            match = match.and(t -> only.equals(t.vanilla()));
        }
        String name = p.getProperty("name");
        if (name != null) {
            if (isPattern(name)) return;
            match = match.and(t -> t.name().equals(name));
            conditions++;
        }
        String large = p.getProperty("chest.large");
        if (large != null) {
            match = match.and(t -> t.large() == Boolean.parseBoolean(large));
            conditions++;
        }
        String professions = p.getProperty("villager.professions");
        if (professions != null) {
            if (professions.contains("@") || professions.contains(":")) return;
            match = match.and(hasProfession(professions));
            conditions++;
        }
        rules.add(new Rule(match, conditions, found));
    }

    private static boolean isPattern(String name) {
        return name.matches("(?i)\\s*i?(pattern|regex|wildcard):.*");
    }

    private static Predicate<Target> hasProfession(String list) {
        List<String> wanted = Arrays.asList(list.trim().split("[\\s,]+"));
        return t -> wanted.contains(t.profession());
    }

    /** Turns a path written in a pack into a full texture id. Tries each place where packs keep textures. */
    static String resolve(String file, String raw, Predicate<String> exists) {
        String path = png(raw.trim().replace('\\', '/'));
        int colon = path.indexOf(':');
        List<String> tries = new ArrayList<>();
        if (colon > 0) {
            tries.add(path);
        } else {
            String namespace = file.substring(0, file.indexOf(':') + 1);
            String folder = file.substring(file.indexOf(':') + 1, file.lastIndexOf('/') + 1);
            if (path.startsWith("~/")) {
                tries.add("minecraft:optifine/" + path.substring(2));
            } else if (path.startsWith("assets/")) {
                tries.add(path.substring("assets/".length()).replaceFirst("/", ":"));
            } else {
                String clean = path.startsWith("/") ? path.substring(1) : path;
                tries.add(namespace + normalize(folder + clean));
                tries.add("minecraft:" + normalize(clean));
                tries.add("minecraft:optifine/" + normalize(clean));
                tries.add(GUI + normalize(clean));
            }
        }
        return tries.stream().filter(exists).findFirst().orElse(null);
    }

    private static String png(String path) {
        return path.endsWith(".png") ? path : path + ".png";
    }

    private static String normalize(String path) {
        List<String> parts = new ArrayList<>();
        for (String part : path.split("/")) {
            if (part.equals("..")) {
                if (!parts.isEmpty()) parts.removeLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.add(part);
            }
        }
        return String.join("/", parts);
    }
}
