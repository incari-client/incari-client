package incari.client.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A server running ViaVersion answers a ping with the client's protocol: only its version's name
 * says it's an old game, and "Auto" joins it as that release.
 */
class PingVersionNamesTest {

    private static final Map<String, Integer> NAMES = Map.ofEntries(
            Map.entry("1.8", 47),
            Map.entry("1.8.8", 47),
            Map.entry("1.8.9", 47),
            Map.entry("1.8.x", 47),
            Map.entry("1.12.2", 340),
            Map.entry("1.13.2", 404),
            Map.entry("1.14.4", 498),
            Map.entry("1.21", 767),
            Map.entry("1.21.x", 774),
            Map.entry("1.21.4", 769));

    private static int older(String name) {
        return ServerVersions.olderNamed(name, version -> NAMES.getOrDefault(version, -1));
    }

    @Test
    void readsTheReleaseASpigotServerNames() {
        assertThat(older("Spigot 1.8.8")).isEqualTo(47);
        assertThat(older("Paper 1.12.2")).isEqualTo(340);
        assertThat(older("1.13.2")).isEqualTo(404);
    }

    @Test
    void readsItBehindLegacyColourCodes() {
        assertThat(older("§71.8.9")).isEqualTo(47);
    }

    @Test
    void aNewerReleasePlaysByTheGamesRules() {
        assertThat(older("Paper 1.14.4")).isEqualTo(-1);
        assertThat(older("Paper 1.21.4")).isEqualTo(-1);
    }

    @Test
    void severalReleasesDontSayWhichThePlayerMeets() {
        assertThat(older("BungeeCord 1.8.x-1.21.x")).isEqualTo(-1);
        assertThat(older("Requires MC 1.8 / 1.21")).isEqualTo(-1);
        // The same release twice is still one.
        assertThat(older("1.8.8 (1.8.9 clients welcome)")).isEqualTo(47);
    }

    @Test
    void aNameWithNoReleaseSaysNothing() {
        assertThat(older("Velocity")).isEqualTo(-1);
        assertThat(older("")).isEqualTo(-1);
    }
}
