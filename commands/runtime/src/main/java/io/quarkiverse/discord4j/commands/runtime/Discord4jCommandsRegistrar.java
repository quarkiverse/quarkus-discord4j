package io.quarkiverse.discord4j.commands.runtime;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import org.jboss.logging.Logger;
import org.reactivestreams.Publisher;

import com.fasterxml.jackson.databind.ObjectMapper;

import discord4j.common.JacksonResources;
import discord4j.core.GatewayDiscordClient;
import discord4j.discordjson.json.ApplicationCommandData;
import discord4j.discordjson.json.ApplicationCommandRequest;
import discord4j.rest.service.ApplicationService;
import io.quarkiverse.discord4j.commands.runtime.config.Discord4jCommandsConfig;
import io.quarkiverse.discord4j.commands.runtime.config.GuildCommandsConfig;
import io.quarkiverse.discord4j.runtime.Discord4jStarter;
import io.quarkus.runtime.StartupEvent;
import io.smallrye.mutiny.unchecked.Unchecked;
import reactor.core.publisher.Mono;

@ApplicationScoped
public class Discord4jCommandsRegistrar {
    private static final Logger LOGGER = Logger.getLogger(Discord4jCommandsRegistrar.class);
    public static volatile List<String> globalCommands = new ArrayList<>();
    public static volatile Map<String, List<String>> guildCommands = new HashMap<>();

    /**
     * Parses the command JSON definitions into Discord4J types. This is deliberately a Jackson 2 mapper from
     * {@link JacksonResources} and not the Jackson 3 mapper managed by Quarkus: the {@code discord-json} model is
     * annotated with Jackson 2 databind annotations and relies on a Jackson 2 {@code PossibleModule}, so a Jackson 3
     * mapper cannot construct types such as {@link ApplicationCommandRequest}. Jackson 2 stays on the classpath, at the
     * version managed by the Quarkus BOM, because Discord4J keeps supporting Java 8, which Jackson 3 does not.
     */
    private static final ObjectMapper OBJECT_MAPPER = JacksonResources.create().getObjectMapper();

    @Inject
    Discord4jStarter starter;

    @Inject
    Instance<GatewayDiscordClient> gatewayInstance;

    private static List<ApplicationCommandRequest> convert(List<String> commands) {
        return commands.stream()
                .map(Unchecked.function(c -> OBJECT_MAPPER.readValue(c, ApplicationCommandRequest.class)))
                .collect(Collectors.toList());
    }

    /**
     * Builds a predicate that selects registered Discord commands which have no matching local JSON definition, i.e. the
     * commands that should be deleted when {@code delete-missing} is enabled. A command matches a local definition when
     * both its name and type are equal, so the predicate returns {@code true} (delete) only for commands absent from
     * {@code localCommands}.
     */
    static Predicate<ApplicationCommandData> filterMissing(List<ApplicationCommandRequest> localCommands) {
        return discordCommand -> {
            for (ApplicationCommandRequest localCommand : localCommands) {
                if (discordCommand.name().equals(localCommand.name()) && discordCommand.type().equals(localCommand.type())) {
                    return false;
                }
            }
            return true;
        };
    }

    public void register(@Observes StartupEvent startup, Discord4jCommandsConfig config) {
        if (!starter.isGatewayInitialized() || starter.isMockMode()) {
            return;
        }

        GatewayDiscordClient gateway = gatewayInstance.get();
        List<Publisher<?>> publishers = new ArrayList<>();
        Mono<Long> idMono = gateway.rest().getApplicationId();
        ApplicationService app = gateway.rest().getApplicationService();

        List<ApplicationCommandRequest> globalCommandRequests = convert(globalCommands);
        String globalCommandsPath = config.globalCommands().path();

        if (!globalCommandRequests.isEmpty()) {
            publishers.add(idMono.flatMapMany(id -> app.bulkOverwriteGlobalApplicationCommand(id, globalCommandRequests)));

            if (config.globalCommands().deleteMissing()) {
                publishers.add(idMono.flatMapMany(id -> app.getGlobalApplicationCommands(id)
                        .filter(filterMissing(globalCommandRequests))
                        .delayUntil(command -> app.deleteGlobalApplicationCommand(id, command.id().asLong())))
                        .doOnNext(command -> LOGGER.debugf(
                                "Deleted global command %s as it does not have a matching JSON file in %s",
                                command.name(), globalCommandsPath)));
            }
        }

        for (Map.Entry<String, List<String>> entry : guildCommands.entrySet()) {
            GuildCommandsConfig commandsConfig = config.guildCommands().get(entry.getKey());
            String guildCommandsPath = commandsConfig.path().orElse(globalCommandsPath + '/' + entry.getKey());
            long guildId = commandsConfig.guildId().orElseThrow(() -> new IllegalStateException(
                    "quarkus.discord4j.guild-commands." + entry.getKey()
                            + ".guild-id is required to register commands in guild "
                            + entry.getKey()));

            List<ApplicationCommandRequest> guildCommandRequests = convert(entry.getValue());

            publishers.add(
                    idMono.flatMapMany(id -> app.bulkOverwriteGuildApplicationCommand(id, guildId, guildCommandRequests)));

            if (commandsConfig.deleteMissing()) {
                publishers.add(idMono.flatMapMany(id -> app.getGuildApplicationCommands(id, guildId)
                        .filter(filterMissing(guildCommandRequests))
                        .delayUntil(command -> app.deleteGuildApplicationCommand(id, guildId, command.id().asLong())))
                        .doOnNext(command -> LOGGER.debugf(
                                "Deleted guild command %s from guild %s (%s) as it does not have a matching JSON file in %s",
                                command.name(), entry.getKey(), guildId, guildCommandsPath)));
            }
        }

        Mono.when(publishers).block();
    }
}
