package cc.funkemunky.bungee;

import cc.funkemunky.bungee.utils.AtlasBungeeProtocol;
import cc.funkemunky.bungee.utils.StringUtils;
import cc.funkemunky.bungee.utils.asm.ClassScanner;
import cc.funkemunky.bungee.utils.asm.Init;
import cc.funkemunky.bungee.utils.reflection.Reflections;
import net.md_5.bungee.BungeeCord;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.config.Configuration;
import net.md_5.bungee.config.ConfigurationProvider;
import net.md_5.bungee.config.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.logging.Level;

public class AtlasBungee extends Plugin {

    public static AtlasBungee INSTANCE;
    public String outChannel = "atlas:in", inChannel = "atlas:out";
    public ScheduledExecutorService executorService;
    private String secret = "";

    public void onEnable() {
        INSTANCE = this;
        executorService = Executors.newSingleThreadScheduledExecutor();

        loadConfig();
        initializeScanner(this);
    }

    public void onDisable() {
        executorService.shutdown();
    }

    public String getSecret() {
        return secret;
    }

    public boolean hasSecret() {
        return AtlasBungeeProtocol.isValidSecret(secret);
    }

    public void setSecret(String secret) {
        this.secret = secret != null ? secret : "";
    }

    private void loadConfig() {
        File dataFolder = getDataFolder();
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            getLogger().log(Level.WARNING, "Could not create AtlasBungee data folder.");
        }

        File configFile = new File(dataFolder, "config.yml");
        ConfigurationProvider provider = ConfigurationProvider.getProvider(YamlConfiguration.class);
        try {
            if (!configFile.exists()) {
                Configuration config = new Configuration();
                String generated = AtlasBungeeProtocol.generateSecret();
                config.set("secret", generated);
                provider.save(config, configFile);
                try {
                    Files.setPosixFilePermissions(configFile.toPath(), PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException | IOException ignored) {
                }
                this.secret = generated;
                getLogger().info("Generated a new shared secret in plugins/AtlasBungee/config.yml. "
                        + "Copy the 'secret' value to 'bungeeSecret' in each backend server's plugins/Atlas/config.yml.");
            } else {
                Configuration config = provider.load(configFile);
                this.secret = config.getString("secret", "");
                if (!hasSecret()) {
                    getLogger().log(Level.WARNING,
                            "No valid 'secret' configured (must be at least " + AtlasBungeeProtocol.MIN_SECRET_LENGTH
                                    + " characters) in plugins/AtlasBungee/config.yml. "
                                    + "All incoming atlas:out plugin messages will be rejected until configured.");
                }
            }
        } catch (IOException e) {
            this.secret = "";
            getLogger().log(Level.SEVERE, "Failed to load plugins/AtlasBungee/config.yml; "
                    + "all incoming atlas:out plugin messages will be rejected.", e);
        }
    }

    public void initializeScanner(Class<? extends Plugin> mainClass, Plugin plugin, boolean loadListeners) {
        ClassScanner.scanFile(null, mainClass)
                .stream()
                .map(Reflections::getClass)
                .filter(c -> {
                    Init ann = c.getAnnotation(Init.class);

                    if(ann == null) return false;

                    if(ann.requirePlugins().length > 0) {
                        if(ann.requireType() == Init.RequireType.ALL) {
                            return Arrays.stream(ann.requirePlugins())
                                    .allMatch(name -> plugin.getProxy().getPluginManager().getPlugin(name) != null);
                        } else {
                            return Arrays.stream(ann.requirePlugins())
                                    .anyMatch(name -> plugin.getProxy().getPluginManager().getPlugin(name) != null);
                        }
                    }
                    return true;
                })
                .sorted(Comparator.comparing(c -> c.getAnnotation(Init.class).priority(), Comparator.reverseOrder()))
                .forEach(c -> {
                    Object obj = c.getParent().equals(mainClass) ? plugin : c.getConstructor().newInstance();

                    if(loadListeners && obj instanceof Listener) {
                        BungeeCord.getInstance().getPluginManager().registerListener(plugin, (Listener)obj);
                        StringUtils.printMessage("&7Registered listeners in object &e" + c.getParent().getSimpleName() + "&7.");
                    }
                });
    }

    public void initializeScanner(Plugin plugin, boolean loadListeners) {
        initializeScanner(plugin.getClass(), plugin, loadListeners);
    }

    public void initializeScanner(Plugin plugin) {
        initializeScanner(plugin, true);
    }
}
