package com.kodari.aimassist;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;

/** All Aim Assist settings. Saved to config/aimassist.properties. */
final class AimConfig {
    private AimConfig() {}

    static final String[] PARTS = {"Head", "Chest", "Feet", "All parts"};

    static boolean weaponOnly = false;   // Weapon Filter
    static boolean friendsSkip = true;
    static boolean vertical = true;
    static boolean allAround = true;     // Aim View: true = also aim behind you, false = front only
    static boolean displayText = true;   // global Display Text
    static boolean showAssist = true;
    static boolean showLock = true;
    static boolean showTarget = true;
    static int smoothness = 70;          // 1..100, higher = smoother (slower)
    static int range = 12;               // 3..20 blocks
    static int lockAngle = 30;           // 5..90 degrees around the crosshair
    static int part = 0;
    static final Set<String> friends = new LinkedHashSet<>();

    static boolean isFriend(String name) {
        return friends.contains(name.toLowerCase(Locale.ROOT));
    }

    static void setFriend(String name, boolean on) {
        String k = name.toLowerCase(Locale.ROOT);
        if (on) friends.add(k); else friends.remove(k);
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("aimassist.properties");
    }

    private static boolean bool(Properties p, String key, boolean def) {
        String v = p.getProperty(key);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    private static int num(Properties p, String key, int def, int min, int max) {
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(p.getProperty(key, String.valueOf(def)).trim())));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    static void load() {
        try {
            Path f = file();
            if (!Files.exists(f)) return;
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(f)) { p.load(in); }
            weaponOnly = bool(p, "weaponOnly", weaponOnly);
            friendsSkip = bool(p, "friendsSkip", friendsSkip);
            vertical = bool(p, "vertical", vertical);
            allAround = bool(p, "allAround", allAround);
            displayText = bool(p, "displayText", displayText);
            showAssist = bool(p, "showAssist", showAssist);
            showLock = bool(p, "showLock", showLock);
            showTarget = bool(p, "showTarget", showTarget);
            smoothness = num(p, "smoothness", smoothness, 1, 100);
            range = num(p, "range", range, 3, 20);
            lockAngle = num(p, "lockAngle", lockAngle, 5, 90);
            part = num(p, "part", part, 0, PARTS.length - 1);
            friends.clear();
            for (String s : p.getProperty("friends", "").split(",")) {
                if (!s.isBlank()) friends.add(s.trim().toLowerCase(Locale.ROOT));
            }
        } catch (Exception e) {
            System.err.println("[aimassist] could not load config: " + e);
        }
    }

    static void save() {
        try {
            Properties p = new Properties();
            p.setProperty("weaponOnly", String.valueOf(weaponOnly));
            p.setProperty("friendsSkip", String.valueOf(friendsSkip));
            p.setProperty("vertical", String.valueOf(vertical));
            p.setProperty("allAround", String.valueOf(allAround));
            p.setProperty("displayText", String.valueOf(displayText));
            p.setProperty("showAssist", String.valueOf(showAssist));
            p.setProperty("showLock", String.valueOf(showLock));
            p.setProperty("showTarget", String.valueOf(showTarget));
            p.setProperty("smoothness", String.valueOf(smoothness));
            p.setProperty("range", String.valueOf(range));
            p.setProperty("lockAngle", String.valueOf(lockAngle));
            p.setProperty("part", String.valueOf(part));
            p.setProperty("friends", String.join(",", friends));
            try (OutputStream out = Files.newOutputStream(file())) { p.store(out, "Aim Assist"); }
        } catch (Exception e) {
            System.err.println("[aimassist] could not save config: " + e);
        }
    }
}
