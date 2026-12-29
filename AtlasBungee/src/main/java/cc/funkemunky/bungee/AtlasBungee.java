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
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.logging.Level;

public class AtlasBungee extends Plugin {

    public static AtlasBungee INSTANCE;
    public String outChannel = "atlas:in", inChannel = "atlas:out";
    public ScheduledExecutorService executorService;
    private volatile String secret = "";
    private volatile boolean allowRemoteCommands = false;
    private volatile Set<String> allowedCommandServers = Collections.emptySet();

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

    public boolean isAllowRemoteCommands() {
        return allowRemoteCommands;
    }

    public boolean isCommandServerAllowed(String serverName) {
        if (!allowRemoteCommands) {
            return false;
        }
        Set<String> allowed = this.allowedCommandServers;
        if (allowed.isEmpty()) {
            return true;
        }
        return serverName != null && allowed.contains(serverName.toLowerCase(Locale.ROOT));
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
                config.set("allowRemoteCommands", false);
                config.set("allowedCommandServers", Collections.emptyList());
                try {
                    Files.createFile(configFile.toPath(),
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException ignored) {
                }
                provider.save(config, configFile);
                this.secret = generated;
                this.allowRemoteCommands = false;
                this.allowedCommandServers = Collections.emptySet();
                getLogger().info("Generated a new shared secret in plugins/AtlasBungee/config.yml. "
                        + "Copy the 'secret' value to 'bungeeSecret' in each backend server's plugins/Atlas/config.yml.");
            } else {
                Configuration config = provider.load(configFile);
                Object rawSecret = config.get("secret");
                if (rawSecret == null) {
                    this.secret = "";
                } else if (rawSecret instanceof String) {
                    this.secret = (String) rawSecret;
                } else {
                    getLogger().log(Level.WARNING,
                            "The 'secret' value in plugins/AtlasBungee/config.yml is not quoted as a string; coercing value. Please wrap it in quotes.");
                    this.secret = String.valueOf(rawSecret);
                }
                this.allowRemoteCommands = config.getBoolean("allowRemoteCommands", false);
                List<String> rawAllowed = config.getStringList("allowedCommandServers");
                Set<String> parsedAllowed = new HashSet<>();
                if (rawAllowed != null) {
                    for (String server : rawAllowed) {
                        if (server != null && !server.trim().isEmpty()) {
                            parsedAllowed.add(server.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
                this.allowedCommandServers = Collections.unmodifiableSet(parsedAllowed);
                if (!hasSecret()) {
                    getLogger().log(Level.WARNING,
                            "No valid 'secret' configured (must be at least " + AtlasBungeeProtocol.MIN_SECRET_LENGTH
                                    + " characters) in plugins/AtlasBungee/config.yml. "
                                    + "All incoming atlas:out plugin messages will be rejected until configured.");
                }
            }
        } catch (Exception e) {
            this.secret = "";
            this.allowRemoteCommands = false;
            this.allowedCommandServers = Collections.emptySet();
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
