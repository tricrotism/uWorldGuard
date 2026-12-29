package com.tricrotism.uworldguard.shared;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.shared.SharedSync.Outcome;
import com.tricrotism.uworldguard.shared.SharedTable.Row;
import com.tricrotism.uworldguard.storage.RegionSerializer;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SharedSyncTest {

    private static final String WORLD = "world";

    /**
     * What the database holds, seen by every server.
     */
    private static final class Database {
        final Map<String, Row> rows = new LinkedHashMap<>();
        long revision;
        int writes;
        boolean down;
        /**
         * The next write is stored, and its answer lost.
         */
        boolean losesAnswer;
        /**
         * Runs once, while a server fetches.
         */
        Runnable meanwhile = () -> {};

        Row row(final String id) {
            return java.util.Objects.requireNonNull(rows.get(WORLD + "/" + id), id);
        }

        void store(final String id, final String data) {
            final Row before = row(id);
            rows.put(WORLD + "/" + id, new Row(WORLD, id, before.origin(), ++revision, SharedTable.State.SHARED, before.parent(), data));
        }

        SharedTable connect() {
            return new SharedTable() {
                private void answer() throws IOException {
                    if (down) {
                        throw new IOException("down");
                    }
                }

                @Override
                public List<Row> since(final long after) throws IOException {
                    answer();
                    final Runnable now = meanwhile;
                    meanwhile = () -> {};
                    now.run();
                    return rows.values().stream().filter(row -> row.revision() > after)
                        .sorted(Comparator.comparingLong(Row::revision)).toList();
                }

                @Override
                public long write(
                    final String world, final String id, final long origin, final State state, final @Nullable String parent,
                    final String data
                ) throws IOException {
                    answer();
                    final Row there = rows.get(world + "/" + id);
                    if (there == null || there.state() != State.SHARED || there.origin() != origin) {
                        return -1;
                    }
                    return put(world, id, origin, state, parent, data);
                }

                private long put(
                    final String world, final String id, final long origin, final State state, final @Nullable String parent,
                    final String data
                ) throws IOException {
                    writes++;
                    rows.put(world + "/" + id, new Row(world, id, origin, ++revision, state, parent, data));
                    if (losesAnswer) {
                        losesAnswer = false;
                        throw new IOException("lost");
                    }
                    return revision;
                }

                @Override
                public long create(final String world, final String id, final @Nullable String parent, final String data)
                    throws IOException {
                    answer();
                    final Row there = rows.get(world + "/" + id);
                    return there != null && there.state() == State.SHARED ? -1
                        : put(world, id, revision + 1, State.SHARED, parent, data);
                }

                @Override
                public void close() {}
            };
        }
    }

    private static final class Server {
        final Database database;
        final Path folder;
        RegionManager regions = new RegionManager();
        final List<String> said = new ArrayList<>();
        SharedSync sync;

        Server(final Database database, final Path folder) {
            this.database = database;
            this.folder = folder;
            this.sync = start();
        }

        private SharedSync start() {
            return new SharedSync(database.connect(), new SharedNames(folder.resolve("shared-regions.yml"), "g", said::add), said::add);
        }

        void restart() throws Exception {
            final RegionManager stored = new RegionManager();
            final RegionSerializer serializer = new RegionSerializer();
            serializer.fromYaml(serializer.toYaml(regions), stored);
            regions = stored;
            sync = start();
        }

        void exchange() throws Exception {
            sync.exchange(Map.of(WORLD, regions));
        }

        void tryExchange() throws Exception {
            try {
                exchange();
            } catch (final IOException _) {
                assertFalse(sync.isAnswering());
            }
        }

        ProtectedRegion define(final String id, final int x) {
            final ProtectedRegion region = new ProtectedCuboidRegion(id, BlockVector3.at(x, 0, 0), BlockVector3.at(x + 5, 9, 5));
            regions.addRegion(region);
            return region;
        }

        ProtectedRegion get(final String id) {
            return java.util.Objects.requireNonNull(regions.getRegion(id), id);
        }
    }

    @TempDir
    private Path folder;
    private final Database database = new Database();

    private Server[] servers(final int count) throws Exception {
        final Server[] servers = new Server[count];
        for (int i = 0; i < count; i++) {
            servers[i] = new Server(database, folder.resolve("server" + i));
            servers[i].exchange();
        }
        return servers;
    }

    private static void exchangeAll(final Server... servers) throws Exception {
        for (int round = 0; round < 2; round++) {
            for (final Server server : servers) {
                server.exchange();
            }
        }
    }

    private Server[] sharingSpawn() throws Exception {
        final Server[] servers = servers(4);
        servers[0].define("Spawn", 0).setFlag(Flags.PVP, State.DENY);
        assertEquals(Outcome.DONE, servers[0].sync.share(WORLD, "spawn"));
        exchangeAll(servers);
        return servers;
    }

    @Test
    void onlyThePickedRegionReachesTheOthers() throws Exception {
        final Server[] servers = servers(4);
        servers[0].define("spawn", 0);
        servers[0].define("own", 20);
        servers[0].sync.share(WORLD, "SPAWN");
        exchangeAll(servers);
        for (final Server server : servers) {
            assertTrue(server.regions.hasRegion("spawn"));
            assertEquals(server == servers[0], server.regions.hasRegion("own"));
            assertTrue(server.sync.isShared(WORLD, "Spawn"));
        }
    }

    @Test
    void everyKindOfEditReachesTheOthersAndNothingEchoes() throws Exception {
        final Server[] servers = sharingSpawn();
        final UUID player = UUID.randomUUID();
        servers[1].get("spawn").setFlag(Flags.PVP, State.ALLOW);
        servers[1].get("spawn").getMembers().addPlayer(player);
        servers[1].get("spawn").setPriority(7);
        exchangeAll(servers);
        for (final Server server : servers) {
            assertEquals(State.ALLOW, server.get("spawn").getFlag(Flags.PVP));
            assertTrue(server.get("spawn").getMembers().containsPlayer(player));
            assertEquals(7, server.get("spawn").getPriority());
            assertEquals("Spawn", server.get("spawn").getId());
        }
        servers[3].regions.redefineRegion(new ProtectedCuboidRegion("Spawn", BlockVector3.at(100, 0, 0), BlockVector3.at(110, 9, 9)));
        exchangeAll(servers);
        assertEquals(100, servers[0].get("spawn").getMinimumPoint().x());

        final int writes = database.writes;
        exchangeAll(servers);
        exchangeAll(servers);
        assertEquals(writes, database.writes, "nobody writes without an edit");
    }

    @Test
    void theLastOfTwoEditsWinsAndOtherRegionsAreNotTouched() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[0].define("shop", 30);
        servers[0].sync.share(WORLD, "shop");
        exchangeAll(servers);
        servers[0].get("spawn").setPriority(1);
        servers[1].get("spawn").setPriority(2);
        servers[2].get("shop").setPriority(3);
        exchangeAll(servers);
        for (final Server server : servers) {
            assertEquals(2, server.get("spawn").getPriority());
            assertEquals(3, server.get("shop").getPriority());
        }
    }

    @Test
    void aRemovedRegionStaysAwayAlsoFromAServerThatWasOff() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[2].regions.removeRegion("spawn");
        exchangeAll(servers[0], servers[1], servers[2]);
        assertFalse(servers[0].regions.hasRegion("spawn"));
        servers[3].restart();
        assertTrue(servers[3].regions.hasRegion("spawn"));
        exchangeAll(servers);
        for (final Server server : servers) {
            assertFalse(server.regions.hasRegion("spawn"));
        }
    }

    @Test
    void unsharingLeavesEveryServerItsOwnCopy() throws Exception {
        final Server[] servers = sharingSpawn();
        assertEquals(Outcome.DONE, servers[1].sync.release(WORLD, "spawn"));
        exchangeAll(servers);
        servers[0].get("spawn").setPriority(9);
        exchangeAll(servers);
        assertEquals(0, servers[2].get("spawn").getPriority());
        assertFalse(servers[2].sync.isShared(WORLD, "spawn"));
        servers[0].regions.removeRegion("spawn");
        exchangeAll(servers);
        assertTrue(servers[2].regions.hasRegion("spawn"));
    }

    @Test
    void aServersOwnRegionIsNeverReplacedWithoutBeingAsked() throws Exception {
        final Server[] servers = servers(2);
        servers[1].define("spawn", 500).setPriority(4);
        servers[0].define("spawn", 0);
        servers[0].sync.share(WORLD, "spawn");
        exchangeAll(servers);
        assertEquals(500, servers[1].get("spawn").getMinimumPoint().x());
        assertEquals(1, servers[1].said.size(), "said once: " + servers[1].said);
        assertEquals(Outcome.TAKEN, servers[1].sync.share(WORLD, "spawn"));
        assertFalse(servers[1].sync.isShared(WORLD, "spawn"));
        servers[1].get("spawn").setPriority(5);
        exchangeAll(servers);
        assertEquals(0, servers[0].get("spawn").getPriority());

        assertEquals(Outcome.DONE, servers[1].sync.take(WORLD, "spawn"));
        assertEquals(0, servers[1].get("spawn").getMinimumPoint().x());
        assertTrue(servers[1].sync.inTheWay().isEmpty());
    }

    @Test
    void parentsComeAlongAndHaveToBeShared() throws Exception {
        final Server[] servers = servers(3);
        final ProtectedRegion town = servers[0].define("town", 0);
        servers[0].define("plot", 2).setParent(town);
        assertEquals(Outcome.PARENT_NOT_SHARED, servers[0].sync.share(WORLD, "plot"));
        servers[0].sync.share(WORLD, "town");
        servers[0].sync.share(WORLD, "plot");
        servers[1].exchange();
        assertSame(servers[1].get("town"), servers[1].get("plot").getParent());
        assertEquals(Outcome.HAS_SHARED_CHILD, servers[1].sync.release(WORLD, "town"));

        exchangeAll(servers);
        servers[2].get("town").setPriority(3);
        exchangeAll(servers);
        assertSame(servers[0].get("town"), servers[0].get("plot").getParent());

        final int writes = database.writes;
        servers[0].regions.removeRegion("town");
        exchangeAll(servers);
        assertNull(servers[2].get("plot").getParent());
        assertEquals(writes + 2, database.writes, "the removal and the child it left, once each");
    }

    @Test
    void aParentThatIsInTheWayIsNotLostForTheOthers() throws Exception {
        final Server[] servers = servers(2);
        servers[1].define("town", 900);
        servers[0].define("plot", 2).setParent(servers[0].define("town", 0));
        servers[0].sync.share(WORLD, "town");
        servers[0].sync.share(WORLD, "plot");
        exchangeAll(servers);
        assertNull(servers[1].get("plot").getParent());
        servers[1].get("plot").setPriority(8);
        exchangeAll(servers);
        assertEquals(8, servers[0].get("plot").getPriority());
        assertSame(servers[0].get("town"), servers[0].get("plot").getParent());

        servers[1].sync.take(WORLD, "town");
        assertSame(servers[1].get("town"), servers[1].get("plot").getParent());
        final int writes = database.writes;
        exchangeAll(servers);
        assertEquals(writes, database.writes);
    }

    @Test
    void theOthersWinAfterAnOutageAndEditsNobodyCrossedAreSent() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[0].define("shop", 30);
        servers[0].sync.share(WORLD, "shop");
        exchangeAll(servers);
        database.down = true;
        assertThrows(IOException.class, servers[0]::exchange);
        assertFalse(servers[0].sync.isAnswering());
        assertEquals(Outcome.NOT_ANSWERING, servers[0].sync.share(WORLD, "own"));
        servers[0].get("spawn").setPriority(1);
        servers[0].get("shop").setPriority(1);
        database.down = false;
        servers[1].get("spawn").setPriority(2);
        servers[1].exchange();
        exchangeAll(servers);
        for (final Server server : servers) {
            assertEquals(2, server.get("spawn").getPriority());
            assertEquals(1, server.get("shop").getPriority());
        }
        assertEquals(1, servers[0].said.size(), servers[0].said.toString());
    }

    @Test
    void aStartWithoutTheDatabaseKnowsWhatIsSharedAndCatchesUp() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[3].restart();
        database.down = true;
        assertThrows(IOException.class, servers[3]::exchange);
        assertTrue(servers[3].regions.hasRegion("spawn"));
        assertTrue(servers[3].sync.isShared(WORLD, "spawn"));
        assertFalse(servers[3].sync.isAnswering());
        database.down = false;
        servers[0].get("spawn").setPriority(6);
        servers[0].exchange();
        servers[3].exchange();
        assertEquals(6, servers[3].get("spawn").getPriority());
    }

    @Test
    void aWorldThatIsLoadedAgainGetsWhatItMissed() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[1].get("spawn").setPriority(3);
        servers[1].sync.exchange(Map.of());
        servers[1].regions = new RegionManager();
        servers[1].exchange();
        assertEquals(3, servers[1].get("spawn").getPriority(), "the last edit before the unload was sent");
        assertEquals(1, database.rows.size());
        assertEquals(SharedTable.State.SHARED, database.rows.get(WORLD + "/spawn").state());
    }

    @Test
    void aFlagOnlyOneServerKnowsSurvivesAnEditElsewhere() throws Exception {
        final Server[] servers = sharingSpawn();
        database.store("spawn", database.row("spawn").data().replace("    flags:\n", "    flags:\n      some-plugin-flag: deny\n"));
        exchangeAll(servers);
        servers[2].get("spawn").setPriority(5);
        exchangeAll(servers);
        assertTrue(database.rows.get(WORLD + "/spawn").data().contains("some-plugin-flag: deny"));
    }

    @Test
    void aRowNobodyCanReadChangesNothing() throws Exception {
        final Server[] servers = sharingSpawn();
        database.store("spawn", "regions:\n  spawn:\n    type: heptagon\n");
        exchangeAll(servers);
        exchangeAll(servers);
        assertEquals(State.DENY, servers[1].get("spawn").getFlag(Flags.PVP));
        assertEquals(1, servers[1].said.size());
    }

    @Test
    void aWriteWhoseAnswerIsLostCountsOnce() throws Exception {
        final Server[] servers = servers(2);
        servers[0].define("spawn", 0);
        database.losesAnswer = true;
        assertThrows(IOException.class, () -> servers[0].sync.share(WORLD, "spawn"));
        servers[0].get("spawn").setPriority(3);
        exchangeAll(servers);
        assertTrue(servers[0].sync.isShared(WORLD, "spawn"));
        assertEquals(3, servers[1].get("spawn").getPriority());

        servers[0].get("spawn").setPriority(4);
        database.losesAnswer = true;
        assertThrows(IOException.class, servers[0]::exchange);
        exchangeAll(servers);
        assertEquals(4, servers[0].get("spawn").getPriority());
        assertEquals(4, servers[1].get("spawn").getPriority());

        servers[1].regions.removeRegion("spawn");
        database.losesAnswer = true;
        assertThrows(IOException.class, servers[1]::exchange);
        exchangeAll(servers);
        assertFalse(servers[0].regions.hasRegion("spawn"));
        assertFalse(servers[1].regions.hasRegion("spawn"));
        assertTrue(servers[0].said.isEmpty(), servers[0].said.toString());
    }

    @Test
    void anEditMadeDuringAnExchangeIsSentAndNotOverwritten() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[1].get("spawn").setPriority(2);
        servers[1].exchange();
        final ProtectedRegion held = servers[0].get("spawn");
        database.meanwhile = () -> held.setPriority(3);
        servers[0].exchange();
        exchangeAll(servers);
        for (final Server server : servers) {
            assertEquals(3, server.get("spawn").getPriority());
            assertTrue(server.said.isEmpty(), server.said.toString());
        }
        database.meanwhile = () -> servers[2].regions.removeRegion("spawn");
        servers[1].get("spawn").setPriority(4);
        servers[1].exchange();
        servers[2].exchange();
        exchangeAll(servers);
        assertFalse(servers[0].regions.hasRegion("spawn"), "removed after the other edit");
    }

    @Test
    void whoeverHoldsARegionGoesOnEditingTheOneInTheWorld() throws Exception {
        final Server[] servers = sharingSpawn();
        final ProtectedRegion held = servers[0].get("spawn");
        final UUID player = UUID.randomUUID();
        held.getOwners().addPlayer(UUID.randomUUID());
        exchangeAll(servers);
        servers[1].get("spawn").setFlag(Flags.PVP, null);
        servers[1].get("spawn").setFlag(Flags.USE, State.DENY);
        servers[1].get("spawn").getOwners().removePlayer(servers[1].get("spawn").getOwners().getPlayers().iterator().next());
        servers[1].get("spawn").getMembers().addGroup("builders");
        exchangeAll(servers);
        assertSame(held, servers[0].get("spawn"));
        assertNull(held.getFlag(Flags.PVP));
        assertEquals(State.DENY, held.getFlag(Flags.USE));
        assertTrue(held.getOwners().isEmpty());
        assertTrue(held.getMembers().containsGroup("builders"));
        held.getMembers().addPlayer(player);
        exchangeAll(servers);
        assertTrue(servers[3].get("spawn").getMembers().containsPlayer(player));
    }

    @Test
    void aParentThatIsNotSharedStaysWhereItWasSet() throws Exception {
        final Server[] servers = sharingSpawn();
        final ProtectedRegion town = servers[0].define("town", 50);
        servers[0].get("spawn").setParent(town);
        exchangeAll(servers);
        assertSame(town, servers[0].get("spawn").getParent());
        assertEquals(1, servers[0].said.size());
        assertEquals(1, servers[1].said.size());
        servers[1].get("spawn").setPriority(3);
        exchangeAll(servers);
        assertSame(town, servers[0].get("spawn").getParent());
        assertEquals(3, servers[0].get("spawn").getPriority());
        servers[0].sync.share(WORLD, "town");
        exchangeAll(servers);
        assertSame(servers[2].get("town"), servers[2].get("spawn").getParent());
    }

    @Test
    void aRegionSharedAgainWhileAServerWasOffDoesNotReplaceItsOwn() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[0].sync.release(WORLD, "spawn");
        servers[0].get("spawn").setPriority(9);
        servers[0].sync.share(WORLD, "spawn");
        servers[3].restart();
        exchangeAll(servers);
        assertEquals(0, servers[3].get("spawn").getPriority());
        assertEquals(1, servers[3].sync.inTheWay().size());
        servers[0].regions.removeRegion("spawn");
        exchangeAll(servers);
        assertTrue(servers[3].regions.hasRegion("spawn"));
    }

    @Test
    void anEditDoesNotShareARegionAgainThatSomebodyReleased() throws Exception {
        final Server[] servers = sharingSpawn();
        servers[0].sync.release(WORLD, "spawn");
        servers[1].get("spawn").setPriority(5);
        exchangeAll(servers);
        assertEquals(SharedTable.State.RELEASED, database.row("spawn").state());
        assertEquals(5, servers[1].get("spawn").getPriority());
        assertEquals(0, servers[0].get("spawn").getPriority());
        assertTrue(servers[0].sync.inTheWay().isEmpty());
    }

    @Test
    void theConsoleNeverGetsAnAddress() {
        assertFalse(SharedRegions.described(new java.sql.SQLException(
            "No suitable driver found for jdbc:mysql://10.0.0.5/x?password=hunter2")).contains("hunter2"));
        assertEquals("SQLException: Communications link failure",
            SharedRegions.described(new java.sql.SQLException("Communications link failure\n\nThe last packet")));
    }

    @Test
    void theGlobalRegionStaysHome() throws Exception {
        final Server[] servers = servers(1);
        servers[0].regions.addRegion(new com.tricrotism.uworldguard.region.GlobalProtectedRegion());
        assertEquals(Outcome.IS_GLOBAL, servers[0].sync.share(WORLD, "__global__"));
        assertEquals(Outcome.NOT_FOUND, servers[0].sync.share(WORLD, "nothing"));
    }

    @Test
    void randomEditsAlwaysEndUpEqualEverywhere() throws Exception {
        for (int seed = 0; seed < 120; seed++) {
            final boolean outages = seed % 2 == 1;
            database.rows.clear();
            final Random random = new Random(seed);
            final Server[] servers = new Server[4];
            for (int i = 0; i < 4; i++) {
                servers[i] = new Server(database, folder.resolve("random" + seed + "-" + i));
                servers[i].exchange();
            }
            for (int step = 0; step < 150; step++) {
                final Server server = servers[random.nextInt(4)];
                final String id = "r" + random.nextInt(6);
                final ProtectedRegion region = server.regions.getRegion(id);
                if (outages && random.nextInt(8) == 0) {
                    database.down = !database.down;
                    database.losesAnswer = !database.down && random.nextBoolean();
                }
                switch (random.nextInt(9)) {
                    case 0 -> {
                        if (region == null && !database.down && server.sync.isAnswering()
                            && Arrays.stream(servers).noneMatch(s -> s.regions.hasRegion(id))) {
                            server.define(id, step);
                            try {
                                if (server.sync.share(WORLD, id) == Outcome.TAKEN) {
                                    server.regions.removeRegion(id);
                                }
                            } catch (final IOException _) {
                                continue;
                            }
                        }
                    }
                    case 1 -> {
                        if (random.nextInt(4) == 0) {
                            server.regions.removeRegion(id);
                        }
                    }
                    case 2, 3 -> {
                        if (region != null) {
                            region.setPriority(random.nextInt(100));
                        }
                    }
                    case 4 -> {
                        if (region != null) {
                            region.getMembers().addPlayer(new UUID(0, random.nextInt(20)));
                        }
                    }
                    case 5 -> {
                        final ProtectedRegion parent = server.regions.getRegion("r" + random.nextInt(6));
                        if (region != null && parent != null) {
                            try {
                                region.setParent(parent);
                            } catch (final IllegalArgumentException _) {
                                continue;
                            }
                        }
                    }
                    case 6 -> {
                        if (random.nextInt(6) == 0) {
                            server.restart();
                        }
                        server.tryExchange();
                    }
                    default -> server.tryExchange();
                }
            }
            database.down = false;
            database.losesAnswer = false;
            for (int round = 0; round < 4; round++) {
                exchangeAll(servers);
            }
            for (final Server server : servers) {
                for (final String id : server.sync.inTheWay().getOrDefault(WORLD, java.util.Set.of())) {
                    assertTrue(outages, "only a restart after a lost answer leaves one, and it is told, seed " + seed);
                    assertEquals(Outcome.DONE, server.sync.take(WORLD, id));
                }
            }
            exchangeAll(servers);
            final int writes = database.writes;
            exchangeAll(servers);
            assertEquals(writes, database.writes, "still writing, seed " + seed);
            for (final Server server : servers) {
                assertEquals(described(servers[0]), described(server), "seed " + seed);
                assertEquals(database.rows.values().stream().filter(row -> row.state() == SharedTable.State.SHARED).count(),
                    described(server).lines().count(), "seed " + seed);
                assertTrue(outages || server.regions.size() == described(server).lines().count(), "seed " + seed);
            }
        }
    }

    private static String described(final Server server) {
        final StringBuilder out = new StringBuilder();
        for (final ProtectedRegion region : server.regions.uwgRegionsById()) {
            if (!server.sync.isShared(WORLD, region.getId())) {
                continue;
            }
            out.append(region.getId()).append(' ').append(region.getMinimumPoint()).append(' ').append(region.getPriority()).append(' ')
                .append(region.getParent() == null ? "-" : region.getParent().getId()).append(' ')
                .append(new java.util.TreeSet<>(region.getMembers().getPlayers())).append('\n');
        }
        return out.toString();
    }
}
