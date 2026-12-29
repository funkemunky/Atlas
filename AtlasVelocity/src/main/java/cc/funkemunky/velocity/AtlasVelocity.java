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
import java.util.Properties;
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

    private MinecraftChannelIdentifier incoming, outgoing;
    private String secret = "";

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
                try (OutputStream out = Files.newOutputStream(configPath)) {
                    props.store(out, "AtlasVelocity shared secret (copy to bungeeSecret in Atlas config.yml)");
                }
                try {
                    Files.setPosixFilePermissions(configPath, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException | IOException ignored) {
                }
                this.secret = generated;
                logger.info("Generated a new shared secret in " + configPath
                        + ". Copy the 'secret' value to 'bungeeSecret' in each backend server's plugins/Atlas/config.yml.");
            } else {
                try (InputStream in = Files.newInputStream(configPath)) {
                    props.load(in);
                }
                this.secret = props.getProperty("secret", "");
                if (!hasSecret()) {
                    logger.log(Level.WARNING,
                            "No valid 'secret' configured (must be at least " + AtlasVelocityProtocol.MIN_SECRET_LENGTH
                                    + " characters) in " + configPath
                                    + ". All incoming atlas:out plugin messages will be rejected until configured.");
                }
            }
        } catch (IOException e) {
            this.secret = "";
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
