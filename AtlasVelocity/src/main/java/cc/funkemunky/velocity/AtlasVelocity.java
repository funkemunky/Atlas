package cc.funkemunky.velocity;

import cc.funkemunky.velocity.listener.PluginListener;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import lombok.Getter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

@Plugin(id = "atlasvelocity", name = "AtlasVelocity", description = "The Atlas Velocity addon.",
        version = "${project.version}", authors = "funkemunky")
@Getter
public class AtlasVelocity {

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;

    public static AtlasVelocity INSTANCE;

    private volatile MinecraftChannelIdentifier incoming, outgoing;
    private volatile String secret = "";
    private volatile boolean allowRemoteCommands = false;
    private volatile Set<String> allowedCommandServers = Collections.emptySet();

    @Inject
    public AtlasVelocity(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        INSTANCE = this;
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent event) {
        loadConfig();
        incoming = MinecraftChannelIdentifier.create("atlas", "out");
        outgoing = MinecraftChannelIdentifier.create("atlas", "in");

        registerChannels();
        server.getEventManager().register(this, new PluginListener());
    }

    public boolean hasSecret() {
        return AtlasVelocityProtocol.isValidSecret(secret);
    }

    public void setSecret(String secret) {
        this.secret = secret != null ? secret : "";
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
        Path configPath = dataDirectory.resolve("config.properties");
        Properties props = new Properties();
        try {
            if (!Files.exists(dataDirectory)) {
                Files.createDirectories(dataDirectory);
            }
            if (!Files.exists(configPath)) {
                String generated = AtlasVelocityProtocol.generateSecret();
                props.setProperty("secret", generated);
                props.setProperty("allowRemoteCommands", "false");
                props.setProperty("allowedCommandServers", "");
                try {
                    Files.createFile(configPath, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException ignored) {
                }
                try (OutputStream out = Files.newOutputStream(configPath)) {
                    props.store(out, "AtlasVelocity shared secret (copy to bungeeSecret in Atlas config.yml)");
                }
                this.secret = generated;
                this.allowRemoteCommands = false;
                this.allowedCommandServers = Collections.emptySet();
                logger.info("Generated a new shared secret in " + configPath
                        + ". Copy the 'secret' value to 'bungeeSecret' in each backend server's plugins/Atlas/config.yml.");
            } else {
                try (InputStream in = Files.newInputStream(configPath)) {
                    props.load(in);
                }
                this.secret = props.getProperty("secret", "");
                this.allowRemoteCommands = Boolean.parseBoolean(props.getProperty("allowRemoteCommands", "false").trim());
                String rawAllowed = props.getProperty("allowedCommandServers", "");
                Set<String> parsedAllowed = new HashSet<>();
                for (String part : rawAllowed.split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty()) {
                        parsedAllowed.add(trimmed.toLowerCase(Locale.ROOT));
                    }
                }
                this.allowedCommandServers = Collections.unmodifiableSet(parsedAllowed);
                if (!hasSecret()) {
                    logger.log(Level.WARNING,
                            "No valid 'secret' configured (must be at least " + AtlasVelocityProtocol.MIN_SECRET_LENGTH
                                    + " characters) in " + configPath
                                    + ". All incoming atlas:out plugin messages will be rejected until configured.");
                }
            }
        } catch (Exception e) {
            this.secret = "";
            this.allowRemoteCommands = false;
            this.allowedCommandServers = Collections.emptySet();
            logger.log(Level.SEVERE, "Failed to load " + configPath
                    + "; all incoming atlas:out plugin messages will be rejected.", e);
        }
    }

    public void registerChannels() {
        server.getChannelRegistrar().register(incoming, outgoing);
    }

    public void unregisterChannels() {
        server.getChannelRegistrar().unregister(incoming, outgoing);
    }
}
