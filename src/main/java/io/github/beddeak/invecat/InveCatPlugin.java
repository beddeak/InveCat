package io.github.beddeak.invecat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.Set;
import java.util.logging.Level;

public final class InveCatPlugin extends JavaPlugin {

    static final Component PREFIX = Component.text("[인벤캣] ", NamedTextColor.GOLD);
    static final String ADMIN = "invecat.admin";

    private Settings settings;
    private Game game;
    private StateFiles state;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        settings = Settings.load(getConfig(), getLogger());
        // Only publish a fully loaded game. Disabling after a read failure must not
        // run shutdown/save against a partially initialized or empty inventory.
        game = null;
        try {
            state = new StateFiles(getDataFolder().toPath(), getServer().getWorlds().getFirst().getUID(), getLogger());
            Game candidate = new Game(this);
            state.load(candidate);
            game = candidate;
        } catch (IOException | InvalidConfigurationException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "게임 상태를 안전하게 불러올 수 없어 InveCat을 비활성화합니다. "
                    + "서버 버전과 plugins/InveCat/data.yml을 확인한 뒤 다시 시작하세요.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(new GameListener(this), this);
        InveCatCommand command = new InveCatCommand(this);
        PluginCommand pluginCommand = getCommand("invecat");
        if (pluginCommand != null) {
            pluginCommand.setExecutor(command);
            pluginCommand.setTabCompleter(command);
        }
        for (Player player : getServer().getOnlinePlayers()) {
            game.onJoin(player);
        }
        getServer().getScheduler().runTaskTimer(this, game::sync, 1L, 1L);
        getServer().getScheduler().runTaskTimer(this, game::tickSecond, 20L, 20L);
        getLogger().info("InveCat " + getPluginMeta().getVersion() + " - " + Credits.AUTHOR);
    }

    @Override
    public void onDisable() {
        if (game != null) {
            game.shutdown();
            saveState();
        }
    }

    Settings settings() {
        return settings;
    }

    Game game() {
        return game;
    }

    void reloadSettings() {
        game.sync();
        Set<GameMode> before = settings.gameModes();
        reloadConfig();
        settings = Settings.load(getConfig(), getLogger());
        game.timer().setInterval(settings.lockSeconds());
        game.gameModesChanged(before);
        game.checkNextSlot();
        game.updateBar();
    }

    void saveSetting(String path, Object value) {
        getConfig().set(path, value);
        saveConfig();
        reloadSettings();
    }

    boolean saveState() {
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            game.save(yaml);
            state.write(yaml);
            return true;
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "게임 상태를 저장하지 못했습니다. 이전 data.yml을 유지합니다.", e);
            return false;
        }
    }
}
