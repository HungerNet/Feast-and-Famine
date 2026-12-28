package com.feastandfamine.paper;

import com.feastandfamine.common.Logger;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Colors the outline of champions. Minecraft takes that color from the mob's team. Paper has an API
 * for teams; Folia has not, so there players are only sent the packets a team would cause. Should
 * that ever fail, outlines are white.
 */
final class OutlineColors {

    private static final String TEAM = "faf_";

    private final boolean folia;
    private final Logger logger;
    private Packets packets;
    private boolean failed;

    OutlineColors(boolean folia, Logger logger) {
        this.folia = folia;
        this.logger = logger;
    }

    /** On the mob's thread. */
    void color(Entity entity, String color) {
        if (failed) return;
        try {
            if (folia) {
                synchronized (this) {
                    if (packets == null) packets = new Packets();
                    packets.add(entity.getUniqueId().toString(), color);
                    for (Player p : Bukkit.getOnlinePlayers()) packets.send(p, color);
                }
                return;
            }
            Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
            Team team = board.getTeam(TEAM + color);
            if (team == null) team = board.registerNewTeam(TEAM + color);
            team.color(NamedTextColor.NAMES.value(color));
            team.addEntity(entity);
        } catch (ReflectiveOperationException | RuntimeException e) {
            failed = true;
            logger.warn("Champions have white outlines: this server does not let the mod color them (" + e + ")");
        }
    }

    void joined(Player player) {
        if (!folia || failed) return;
        synchronized (this) {
            if (packets == null) return;
            try {
                for (String color : packets.teams.keySet()) packets.send(player, color);
            } catch (ReflectiveOperationException | RuntimeException e) {
                failed = true;
            }
        }
    }

    /** The server's own classes, which have the same names on every Folia version. */
    private static final class Packets {
        final Map<String, Object> teams = new HashMap<>();
        private final Class<?> teamClass = Class.forName("net.minecraft.world.scores.PlayerTeam");
        private final Class<?> scoreboardClass = Class.forName("net.minecraft.world.scores.Scoreboard");
        private final Object scoreboard = scoreboardClass.getConstructor().newInstance();
        private final Method create = Class.forName("net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket")
                .getMethod("createAddOrModifyPacket", teamClass, boolean.class);

        Packets() throws ReflectiveOperationException {}

        void add(String entry, String color) throws ReflectiveOperationException {
            Object team = teams.get(color);
            if (team == null) {
                Constructor<?> c = teamClass.getConstructor(scoreboardClass, String.class);
                team = c.newInstance(scoreboard, TEAM + color);
                for (Method m : teamClass.getMethods()) {
                    if (!m.getName().equals("setColor") || m.getParameterCount() != 1) continue;
                    String name = color.toUpperCase(Locale.ROOT);
                    if (m.getParameterTypes()[0] == Optional.class) m.invoke(team, Optional.of(constant("net.minecraft.world.scores.TeamColor", name)));
                    else m.invoke(team, constant(m.getParameterTypes()[0].getName(), name));
                }
                teams.put(color, team);
            }
            @SuppressWarnings("unchecked")
            Collection<String> players = (Collection<String>) teamClass.getMethod("getPlayers").invoke(team);
            players.add(entry);
        }

        private static Object constant(String type, String name) throws ReflectiveOperationException {
            return Class.forName(type).getField(name).get(null);
        }

        void send(Player player, String color) throws ReflectiveOperationException {
            Object packet = create.invoke(null, teams.get(color), true);
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object connection = handle.getClass().getField("connection").get(handle);
            for (Method m : connection.getClass().getMethods()) {
                if (m.getName().equals("send") && m.getParameterCount() == 1) {
                    m.invoke(connection, packet);
                    return;
                }
            }
            throw new NoSuchMethodException("send");
        }
    }
}
