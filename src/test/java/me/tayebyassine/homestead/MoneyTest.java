package me.tayebyassine.homestead;

import me.tayebyassine.homestead.borders.ChunkBorder;
import me.tayebyassine.homestead.commands.standard.ClaimCommand;
import me.tayebyassine.homestead.commands.standard.UnclaimCommand;
import me.tayebyassine.homestead.commands.standard.subcommands.DeleteRegionSubCmd;
import me.tayebyassine.homestead.commands.standard.subcommands.DepositBankSubCmd;
import me.tayebyassine.homestead.commands.standard.subcommands.WithdrawBankSubCmd;
import me.tayebyassine.homestead.cooldown.Cooldown;
import me.tayebyassine.homestead.events.MemberTaxes;
import me.tayebyassine.homestead.events.RegionRent;
import me.tayebyassine.homestead.gui.PaginationMenu;
import me.tayebyassine.homestead.gui.menus.region.AllRegionsMenu;
import me.tayebyassine.homestead.gui.menus.region.ClaimedChunksMenu;
import me.tayebyassine.homestead.gui.menus.region.MiscellaneousSettingsMenu;
import me.tayebyassine.homestead.gui.menus.rent.RentConfigMenu;
import me.tayebyassine.homestead.gui.menus.rent.RentConfirmationMenu;
import me.tayebyassine.homestead.integrations.vault.EconomyProvider;
import me.tayebyassine.homestead.listeners.player.PlayerAutoClaimListener;
import me.tayebyassine.homestead.listeners.player.PlayerDeathListener;
import me.tayebyassine.homestead.listeners.signs.CustomSignsListener;
import me.tayebyassine.homestead.managers.ChunkManager;
import me.tayebyassine.homestead.managers.MemberManager;
import me.tayebyassine.homestead.managers.RegionManager;
import me.tayebyassine.homestead.managers.WarManager;
import me.tayebyassine.homestead.models.Region;
import me.tayebyassine.homestead.models.RegionChunk;
import me.tayebyassine.homestead.models.RegionMember;
import me.tayebyassine.homestead.models.SubArea;
import me.tayebyassine.homestead.models.War;
import me.tayebyassine.homestead.models.serialize.SeBlock;
import me.tayebyassine.homestead.models.serialize.SeRent;
import me.tayebyassine.homestead.resources.ResourceType;
import me.tayebyassine.homestead.resources.Resources;
import me.tayebyassine.homestead.resources.files.ConfigFile;
import me.tayebyassine.homestead.resources.files.RegionsFile;
import me.tayebyassine.homestead.sessions.AutoClaimSession;
import me.tayebyassine.homestead.sessions.PlayerInputSession;
import me.tayebyassine.homestead.sessions.TargetRegionSession;
import me.tayebyassine.homestead.util.java.Formatter;
import me.tayebyassine.homestead.util.java.Placeholder;
import me.tayebyassine.homestead.util.minecraft.chat.Messages;
import me.tayebyassine.homestead.util.minecraft.chunks.PersistentChunkTicket;
import me.tayebyassine.homestead.util.minecraft.limits.Limits;
import me.tayebyassine.homestead.util.minecraft.players.DelayedTeleport;
import me.tayebyassine.homestead.util.minecraft.players.OwedMoney;
import me.tayebyassine.homestead.util.minecraft.players.PlayerBank;
import me.tayebyassine.homestead.util.minecraft.players.PlayerSound;
import me.tayebyassine.homestead.util.minecraft.threads.TaskHandle;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Money is neither made nor lost, whatever happens between the question and the payment. */
class MoneyTest extends LandFixture {

    private final List<MockedStatic<?>> statics = new ArrayList<>();
    private final List<String> said = new ArrayList<>();
    private final Map<UUID, Double> balances = new HashMap<>();
    /** Runs once, after the next question for a balance. */
    private Runnable afterQuestion;
    /** The region must not change hands or renters during a payment. */
    private Object held;
    /** What the economy does with deposits: it pays, refuses or throws. */
    private String economyDoes;
    private RegionsFile config;
    private EconomyProvider economy;

    @BeforeEach
    void start() {
        config = Resources.get(ResourceType.Regions);
        fake(Cooldown.class);
        fake(PlayerSound.class);
        fake(ChunkBorder.class);
        fake(PersistentChunkTicket.class);
        fake(me.tayebyassine.homestead.managers.LogManager.class);
        fake(Formatter.class);
        MockedStatic<Limits> limits = fake(Limits.class);
        limits.when(() -> Limits.getRegionLimit(Mockito.any(), Mockito.any())).thenReturn(1000);
        for (Player player : List.of(owner, friend, stranger, visitor)) {
            UUID id = player.getUniqueId();
            Mockito.when(Homestead.getInstance().getOfflinePlayerSync(id)).thenReturn(player);
            Mockito.when(player.getKiller()).thenReturn(null);
            Mockito.when(player.hasPermission(Mockito.anyString())).thenAnswer(call -> !call.getArgument(0).equals("homestead.operator"));
        }
        messages.when(() -> Messages.send(Mockito.any(Player.class), Mockito.anyString())).thenAnswer(call -> said.add(call.getArgument(1)));
        messages.when(() -> Messages.send(Mockito.any(Player.class), Mockito.anyString(), Mockito.any(Object[].class)))
                .thenAnswer(call -> said.add(call.getArgument(1)));
        economy = Mockito.mock(EconomyProvider.class);
        Mockito.when(Homestead.VAULT.getEconomy()).thenReturn(economy);
        Mockito.when(economy.getBalance(Mockito.any())).thenAnswer(call -> {
            double seen = balance(call.getArgument(0));
            Runnable then = afterQuestion;
            afterQuestion = null;
            if (then != null) then.run();
            return seen;
        });
        Mockito.when(economy.deposit(Mockito.any(), Mockito.anyDouble())).thenAnswer(call -> pay(call.getArgument(0), call.getArgument(1)));
        Mockito.when(economy.withdraw(Mockito.any(), Mockito.anyDouble())).thenAnswer(call -> pay(call.getArgument(0), -call.getArgument(1, Double.class)));
        TargetRegionSession.SESSIONS.clear();
        TargetRegionSession.newSession(owner, region);
    }

    @AfterEach
    void stop() {
        AutoClaimSession.SESSIONS.clear();
        TargetRegionSession.SESSIONS.clear();
        DelayedTeleport.tasks.clear();
        DelayedTeleport.initialLocations.clear();
        statics.forEach(MockedStatic::close);
    }

    private <T> MockedStatic<T> fake(Class<T> type) {
        MockedStatic<T> mock = Mockito.mockStatic(type);
        statics.add(mock);
        return mock;
    }

    private double balance(OfflinePlayer player) {
        return balances.getOrDefault(player.getUniqueId(), 0d);
    }

    private boolean pay(OfflinePlayer player, double amount) {
        if (amount > 0 && "refuse".equals(economyDoes)) return false;
        if (amount > 0 && "throw".equals(economyDoes)) throw new IllegalStateException("test");
        if (held != null && amount < 0) assertTrue(Thread.holdsLock(held), "paid without the region");
        if (balance(player) + amount < 0) return false;
        balances.merge(player.getUniqueId(), amount, Double::sum);
        return true;
    }

    private void has(Player player, double amount) {
        balances.put(player.getUniqueId(), amount);
    }

    /** The player spends everything elsewhere, right after he was asked. */
    private void spends(Player player) {
        afterQuestion = () -> balances.remove(player.getUniqueId());
    }

    private void onEvent(Consumer<Event> listener) {
        org.bukkit.plugin.PluginManager events = Bukkit.getServer().getPluginManager();
        Mockito.doAnswer(call -> {
            listener.accept(call.getArgument(0));
            return null;
        }).when(events).callEvent(Mockito.any());
    }

    @Test
    void aWithdrawalSaysWhetherItWasPaid() {
        has(owner, 10);
        assertTrue(PlayerBank.withdrawIfDue(owner, 4));
        assertFalse(PlayerBank.withdrawIfDue(owner, 7));
        Mockito.clearInvocations(economy);
        for (double free : new double[]{0, -1, Double.NEGATIVE_INFINITY}) assertTrue(PlayerBank.withdrawIfDue(owner, free));
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY}) assertFalse(PlayerBank.withdrawIfDue(owner, bad));
        Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(false);
        assertFalse(PlayerBank.withdrawIfDue(owner, 1));
        assertTrue(PlayerBank.withdrawIfDue(owner, 0));
        Mockito.verifyNoInteractions(economy);
        assertEquals(6, balance(owner));
    }

    @Test
    void aDepositThatWasNotPaidIsNone() {
        has(owner, 100);
        spends(owner);
        new DepositBankSubCmd().onExecution(owner, new String[]{"40"});
        assertEquals(List.of("commands.deposit.7"), said);
        assertEquals(0, region.getBank());
        has(owner, 100);
        new DepositBankSubCmd().onExecution(owner, new String[]{"40"});
        assertEquals(40, region.getBank());
        assertEquals(60, balance(owner));
    }

    @Test
    void aProviderRefusalIsNotReportedAsAnInsufficientBalance() {
        has(owner, 100);
        Mockito.doReturn(false).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());
        new DepositBankSubCmd().onExecution(owner, new String[]{"40"});
        assertEquals(List.of("common.transaction_failed"), said);
        assertEquals(0, region.getBank());
        assertEquals(100, balance(owner));
    }

    @Test
    void aProviderRefusalDoesNotEvictAMemberWithFunds() {
        Homestead.MEMBER_CACHE.remove(10000L + visitor.getUniqueId().getLeastSignificantBits());
        RegionMember row = MemberManager.getMemberOfRegion(10, friend);
        row.setTaxesAt(1);
        region.setTaxes(10);
        has(friend, 50);
        Mockito.doReturn(false).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());

        MemberTaxes.trigger();

        assertTrue(MemberManager.isMemberOfRegion(region, friend));
        assertEquals(1, row.getTaxesAt());
        assertEquals(0, region.getBank());
        assertEquals(50, balance(friend));

        Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(false);
        MemberTaxes.trigger();
        assertTrue(MemberManager.isMemberOfRegion(region, friend));
        assertEquals(1, row.getTaxesAt());
    }

    @Test
    void taxesThatWereNotPaidAreNone() {
        Homestead.MEMBER_CACHE.remove(10000L + visitor.getUniqueId().getLeastSignificantBits());
        RegionMember row = MemberManager.getMemberOfRegion(10, friend);
        row.setTaxesAt(1);
        region.setTaxes(10);
        has(friend, 50);
        MemberTaxes.trigger();
        assertEquals(10, region.getBank());
        assertEquals(40, balance(friend));
        row.setTaxesAt(1);
        spends(friend);
        MemberTaxes.trigger();
        assertEquals(10, region.getBank());
        assertFalse(MemberManager.isMemberOfRegion(region, friend), "as one who cannot pay");
    }

    @Test
    void aTeleportThatWasNotPaidIsNone() {
        Mockito.when(config.isDelayedTeleportEnabled()).thenReturn(true);
        Mockito.when(config.getDelayedTeleportPrice()).thenReturn(5.0);
        TaskHandle task = Mockito.mock(TaskHandle.class);
        Mockito.doAnswer(call -> {
            call.getArgument(1, Runnable.class).run();
            return task;
        }).when(Homestead.getInstance()).runPlayerTaskLater(Mockito.any(), Mockito.any(), Mockito.anyInt());
        Mockito.when(owner.getLocation()).thenAnswer(call -> at(OWN));
        has(owner, 10);
        spends(owner);
        new DelayedTeleport(owner, at(SECOND));
        assertTrue(said.contains("common.teleport_error_cannot_pay"));
        assertFalse(said.contains("common.teleport_success"));
        DelayedTeleport.tasks.clear();
        has(owner, 10);
        new DelayedTeleport(owner, at(SECOND));
        assertTrue(said.contains("common.teleport_success"));
        assertEquals(5, balance(owner));
        said.clear();
        DelayedTeleport.tasks.clear();
        Mockito.when(config.getDelayedTeleportPrice()).thenReturn(0.0);
        has(owner, -1);
        new DelayedTeleport(owner, at(SECOND));
        assertTrue(said.contains("common.teleport_success"), "nothing to pay");
    }

    private void claims() {
        said.clear();
        Mockito.when(owner.getLocation()).thenAnswer(call -> at(FREE));
        Mockito.when(world.getChunkAt(Mockito.anyInt(), Mockito.anyInt(), Mockito.anyBoolean())).thenAnswer(call -> chunk(call.getArgument(0)));
        new ClaimCommand().onDefaultExecution(owner, new String[0]);
    }

    private void autoClaims() {
        said.clear();
        AutoClaimSession.newSession(owner);
        Mockito.when(owner.getLocation()).thenAnswer(call -> at(FREE));
        PlayerMoveEvent move = Mockito.mock(PlayerMoveEvent.class);
        Mockito.when(move.getPlayer()).thenReturn(owner);
        new PlayerAutoClaimListener().onPlayerMove(move);
    }

    @Test
    void aClaimThatWasNotPaidIsNone() {
        Mockito.when(config.getChunkPrice()).thenReturn(5.0);
        Mockito.when(Resources.<ConfigFile>get(ResourceType.Config).regenerateChunksWithFAWE()).thenReturn(true);
        for (Runnable claim : List.<Runnable>of(this::claims, this::autoClaims)) {
            has(owner, 8);
            spends(owner);
            claim.run();
            assertEquals(List.of("commands.claim.7"), said);
            assertFalse(ChunkManager.isChunkClaimed(chunk(FREE)));
            Mockito.verify(Homestead.getInstance(), Mockito.never().description("what stands there stays")).runAsyncTask(Mockito.any());
            has(owner, 8);
            claim.run();
            assertTrue(ChunkManager.isChunkClaimedByRegion(10, chunk(FREE)));
            assertEquals(3, balance(owner));
            assertTrue(ChunkManager.undoClaim(10, chunk(FREE)));
        }
    }

    @Test
    void aClaimIsUndoneOnceAndByItsRegion() {
        Mockito.when(Resources.<ConfigFile>get(ResourceType.Config).regenerateChunksWithFAWE()).thenReturn(true);
        assertFalse(ChunkManager.undoClaim(12, chunk(OWN)));
        assertFalse(ChunkManager.undoClaim(10, chunk(FREE)));
        assertEquals(ChunkManager.Error.CHUNK_NOT_FOUND, ChunkManager.forceUnclaimChunk(neighbour, chunk(OWN)));
        Mockito.verify(Homestead.getInstance(), Mockito.never().description("the land of another region")).runAsyncTask(Mockito.any());
        assertTrue(ChunkManager.isChunkClaimedByRegion(10, chunk(OWN)));
        assertNull(ChunkManager.forceUnclaimChunk(region, chunk(OWN)));
        Mockito.verify(Homestead.getInstance()).runAsyncTask(Mockito.any());
        assertEquals(ChunkManager.Error.CHUNK_NOT_FOUND, ChunkManager.forceUnclaimChunk(region, chunk(OWN)));
        assertFalse(ChunkManager.undoClaim(10, chunk(OWN)));

        // Two threads have found the row.
        assertNull(ChunkManager.claimChunk(region, chunk(FREE)));
        RegionChunk row = ChunkManager.findChunk(chunk(FREE));
        assertTrue(ChunkManager.undoClaim(10, chunk(FREE)));
        Homestead.POSITION_INDEXED_CHUNK_CACHE.add(row);
        assertFalse(ChunkManager.undoClaim(10, chunk(FREE)));
        Homestead.POSITION_INDEXED_CHUNK_CACHE.remove(row);
    }

    private void unclaims() {
        Mockito.when(owner.getLocation()).thenAnswer(call -> at(OWN));
        new UnclaimCommand().onDefaultExecution(owner, new String[0]);
    }

    private void unclaimsInMenu() {
        Mockito.doReturn(null).when(Homestead.getInstance()).runPlayerTask(Mockito.any(), Mockito.any());
        Mockito.doAnswer(call -> {
            call.getArgument(1, Runnable.class).run();
            return null;
        }).when(Homestead.getInstance()).runLocationTask(Mockito.any(), Mockito.any());
        try {
            Method method = ClaimedChunksMenu.class.getDeclaredMethod("handleUnclaim", Player.class, Region.class, RegionChunk.class, PaginationMenu.ClickContext.class);
            method.setAccessible(true);
            method.invoke(Mockito.mock(ClaimedChunksMenu.class, Mockito.CALLS_REAL_METHODS), owner, region,
                    new RegionChunk(110, 10, WORLD, OWN, 0, 1, false), Mockito.mock(PaginationMenu.ClickContext.class));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aChunkIsPaidBackOnce() {
        Mockito.when(config.getChunkPrice()).thenReturn(5.0);
        boolean told = false;
        for (Runnable unclaim : List.<Runnable>of(this::unclaims, this::unclaimsInMenu)) {
            balances.clear();
            said.clear();
            // Another member gives up the same chunk at the same moment, and one more of the region.
            onEvent(event -> {
                assertTrue(ChunkManager.undoClaim(10, chunk(OWN)));
                assertTrue(ChunkManager.undoClaim(10, chunk(FREE2)));
            });
            assertNull(ChunkManager.claimChunk(region, chunk(FREE2)));
            if (!ChunkManager.isChunkClaimed(chunk(OWN))) assertNull(ChunkManager.claimChunk(region, chunk(OWN)));
            unclaim.run();
            assertEquals(0, balance(owner));
            assertFalse(said.contains("commands.unclaim.5"));
            assertTrue(said.isEmpty() || said.equals(List.of("commands.unclaim.3")), said.toString());
            told |= !said.isEmpty();
            onEvent(event -> { });
            assertNull(ChunkManager.claimChunk(region, chunk(OWN)));
            unclaim.run();
            assertEquals(5, balance(owner));
            assertFalse(ChunkManager.isChunkClaimed(chunk(OWN)));
        }
        assertTrue(told, "the command says why");
    }

    /** Another plugin may know that a chunk cost nothing (a land item claims it for free): then nothing comes back for it. */
    @Test
    void whatCostNothingGivesNothingBack() {
        Mockito.when(config.getChunkPrice()).thenReturn(5.0);
        for (Runnable unclaim : List.<Runnable>of(this::unclaims, this::unclaimsInMenu)) {
            for (double[] refund : new double[][]{{0, 0}, {-3, 0}, {Double.NaN, 0}, {Double.POSITIVE_INFINITY, 0}, {2, 2}}) {
                balances.clear();
                if (!ChunkManager.isChunkClaimed(chunk(OWN))) assertNull(ChunkManager.claimChunk(region, chunk(OWN)));
                int[] asked = {0};
                onEvent(event -> {
                    if (!(event instanceof me.tayebyassine.homestead.api.events.chunk.ChunkUnclaimEvent given)) return;
                    assertEquals(5, given.getRefund(), "the price, before anyone changes it");
                    given.setRefund(refund[0]);
                    asked[0]++;
                });
                unclaim.run();
                assertEquals(1, asked[0]);
                assertFalse(ChunkManager.isChunkClaimed(chunk(OWN)));
                assertEquals(refund[1], balance(owner), "refund " + refund[0]);
            }
        }
        assertEquals(0, new me.tayebyassine.homestead.api.events.chunk.ChunkUnclaimEvent(region, chunk(OWN)).getRefund());
    }

    @Test
    void whoIsSecondIsToldThatNobodyHasTheChunk() {
        Mockito.when(owner.getLocation()).thenAnswer(call -> at(OWN));
        try (MockedStatic<ChunkManager> chunks = Mockito.mockStatic(ChunkManager.class, Mockito.CALLS_REAL_METHODS)) {
            chunks.when(() -> ChunkManager.forceUnclaimChunk(Mockito.any(Region.class), Mockito.any())).thenReturn(ChunkManager.Error.CHUNK_NOT_FOUND);
            new me.tayebyassine.homestead.commands.operator.ForceUnclaimCommand().onDefaultExecution(owner, new String[0]);
            assertEquals(List.of("commands.op_forceunclaim.1"), said);
        }
    }

    // ---- sale ----

    private Block sellSign() {
        Mockito.when(config.getBoolean("selling.enabled")).thenReturn(true);
        Block block = block(OWN);
        Sign sign = Mockito.mock(Sign.class);
        PersistentDataContainer container = Mockito.mock(PersistentDataContainer.class);
        Mockito.when(sign.getBlock()).thenReturn(block);
        Mockito.when(sign.getLine(Mockito.anyInt())).thenAnswer(call -> List.of("[HSell]", "land10", "$100", "").get(call.getArgument(0)));
        Mockito.when(sign.getPersistentDataContainer()).thenReturn(container);
        String id = owner.getUniqueId().toString();
        Mockito.when(container.get(Mockito.any(), Mockito.any())).thenReturn(id);
        Mockito.when(block.getType()).thenReturn(Material.OAK_SIGN);
        Mockito.when(block.getState()).thenReturn(sign);
        return block;
    }

    private void buys(Player player, Block block) {
        PlayerInteractEvent event = event(PlayerInteractEvent.class);
        Mockito.when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        Mockito.when(event.getPlayer()).thenReturn(player);
        Mockito.when(event.getClickedBlock()).thenReturn(block);
        new CustomSignsListener().onPlayerRightClickSign(event);
    }

    @Test
    void aRegionIsSoldOnce() {
        Block sign = sellSign();
        held = region;
        has(stranger, 150);
        spends(stranger);
        buys(stranger, sign);
        assertEquals(List.of("signs.6"), said);
        assertTrue(region.isOwner(owner));
        assertEquals(0, balance(owner));
        Mockito.verify(sign, Mockito.never()).breakNaturally();

        said.clear();
        has(stranger, 150);
        Player second = player("second", 6);
        UUID id = second.getUniqueId();
        Mockito.when(Homestead.getInstance().getOfflinePlayerSync(id)).thenReturn(second);
        has(second, 170);
        afterQuestion = () -> buys(second, sign);
        buys(stranger, sign);
        assertEquals(List.of("signs.10", "signs.12"), said);
        assertTrue(region.isOwner(second));
        assertEquals(70, balance(second));
        assertEquals(150, balance(stranger));
        assertEquals(100, balance(owner));
        Mockito.verify(sign, Mockito.times(1)).breakNaturally();
    }

    // ---- rent ----

    private SubArea area() {
        SubArea area = new SubArea(20, 10, "s", WORLD, Mockito.mock(SeBlock.class), Mockito.mock(SeBlock.class), 0, new SeRent(), 1);
        Homestead.SUBAREA_CACHE.putOrUpdate(area);
        return area;
    }

    private static SeRent offer() {
        return new SeRent((UUID) null, 60_000, 0, -1, 20, 100);
    }

    private static SeRent rented(Player renter) {
        return new SeRent(renter.getUniqueId(), 60_000, 1, 2, 20, 100);
    }

    @SuppressWarnings("unchecked")
    private static void click(Class<?> menu, String handler, Object... arguments) {
        InventoryClickEvent event = Mockito.mock(InventoryClickEvent.class);
        Mockito.when(event.isLeftClick()).thenReturn(true);
        try {
            for (Method method : menu.getDeclaredMethods()) {
                if (!method.getName().equals(handler)) continue;
                method.setAccessible(true);
                ((BiConsumer<Player, InventoryClickEvent>) method.invoke(null, arguments)).accept((Player) arguments[0], event);
                return;
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        fail(handler);
    }

    private List<String> rents(SubArea area, SeRent offer) {
        return rents(area, offer, shownOf(offer));
    }

    private List<String> rents(SubArea area, SeRent offer, SeRent shown) {
        said.clear();
        click(RentConfirmationMenu.class, "handleAccept", stranger, region, area, shown);
        return said;
    }

    /** The offer as the menu shows it when it opens. */
    private static SeRent shownOf(SeRent offer) {
        return new SeRent((UUID) null, offer.getDuration(), 0, -1, offer.getSecurityDeposit(), offer.getPrice());
    }

    @Test
    void anOfferThatChangedAfterItWasShownIsNotTaken() {
        SubArea area = area();
        for (SubArea what : new SubArea[]{area, null}) {
            for (String change : List.of("price", "deposit", "duration")) {
                balances.clear();
                region.setRent(offer());
                area.setRent(offer());
                SeRent offer = rentOf(region, what);
                SeRent shown = shownOf(offer);
                switch (change) {
                    case "price" -> offer.setPrice(900);
                    case "deposit" -> offer.setSecurityDeposit(700);
                    default -> offer.setDuration(1);
                }
                has(stranger, 2000);
                assertEquals(List.of("commands.rent.17"), rents(what, offer, shown), change);
                assertEquals(2000, balance(stranger), change);
                assertEquals(0, balance(owner), change);
                assertFalse(rentOf(region, what).hasRenter(), change);
            }
            // Unchanged: what was shown is paid and kept.
            region.setRent(offer());
            area.setRent(offer());
            has(stranger, 500);
            assertEquals(List.of(what != null ? "signs.9" : "signs.8"), rents(what, rentOf(region, what)));
            SeRent rent = rentOf(region, what);
            assertEquals(stranger.getUniqueId(), rent.getRenterId());
            assertEquals(380, balance(stranger));
            assertEquals(20, rent.getPaidDeposit());
            assertEquals(60_000, rent.getDuration());
        }
    }

    @Test
    void aDetachedConfirmationCannotBypassAReplacedOrMutatedOffer() {
        SubArea area = area();
        for (SubArea what : new SubArea[]{area, null}) {
            // HS-RENT-1 (1): Player A opens confirmation on R1 ($100). Player B rents (replacing rent with R2) and ends R2.
            // Owner raises R2 price to $5000. Player A clicking Accept must see commands.rent.17, NOT bypass R2 via stale R1.
            balances.clear();
            SeRent r1 = offer();
            if (what != null) what.setRent(r1);
            else region.setRent(r1);
            SeRent shown = shownOf(r1);

            SeRent r2 = rented(visitor);
            assertTrue(what != null ? what.startRent(r2) : region.startRent(r2));
            assertTrue(what != null ? what.endRent() : region.endRent());
            assertSame(r2, rentOf(region, what));
            r2.setPrice(5000);

            has(stranger, 10_000);
            assertEquals(List.of("commands.rent.17"), rents(what, r1, shown), "detached R1 must not bypass replaced R2");
            assertEquals(10_000, balance(stranger));
            assertFalse(rentOf(region, what).hasRenter());

            // HS-RENT-1 (2): Live offer mutated inside RentStartEvent before synchronized lock must be rejected cleanly.
            SeRent live = offer();
            if (what != null) what.setRent(live);
            else region.setRent(live);
            SeRent shown2 = shownOf(live);
            onEvent(ev -> live.setPrice(999));
            try {
                assertEquals(List.of("commands.rent.17"), rents(what, live, shown2), "live mutation during RentStartEvent must be rejected");
                assertEquals(10_000, balance(stranger));
                assertFalse(rentOf(region, what).hasRenter());
            } finally {
                onEvent(ev -> { });
            }

            // HS-RENT-1 (3): Failed withdrawIfDue must restore liveRent (not a stale detached offer).
            SeRent live3 = offer();
            if (what != null) what.setRent(live3);
            else region.setRent(live3);
            has(stranger, 500);
            spends(stranger);
            assertEquals(List.of("signs.4"), rents(what, live3, shownOf(live3)));
            assertSame(live3, rentOf(region, what), "failed withdraw must restore the live SeRent instance");
        }
    }

    @Test
    void aRentIsPaidByTheOneWhoGetsIt() {
        SubArea area = area();
        for (SubArea what : new SubArea[]{area, null}) {
            balances.clear();
            region.setRent(offer());
            area.setRent(offer());
            held = what != null ? what : region;

            has(stranger, 500);
            spends(stranger);
            assertEquals(List.of("signs.4"), rents(what, offer()));
            assertFalse(region.getRent().hasRenter() || area.getRent().hasRenter());
            assertEquals(0, balance(owner));

            // A refusal costs nothing.
            has(stranger, 500);
            onEvent(event -> ((org.bukkit.event.Cancellable) event).setCancelled(true));
            assertEquals(List.of(), rents(what, offer()));
            assertEquals(500, balance(stranger));
            assertEquals(0, balance(owner));
            assertFalse(region.getRent().hasRenter() || area.getRent().hasRenter());
            onEvent(event -> { });

            // Another player was faster.
            afterQuestion = () -> {
                if (what != null) area.setRent(rented(visitor));
                else region.setRent(rented(visitor));
            };
            assertEquals(List.of("commands.rent.13"), rents(what, offer()));
            assertEquals(500, balance(stranger));
            assertEquals(visitor.getUniqueId(), (what != null ? area.getRent() : region.getRent()).getRenterId());
            region.setRent(offer());
            area.setRent(offer());

            // The owner changes the offer during the payment: what is paid is what is received.
            SeRent offer = offer();
            afterQuestion = () -> {
                offer.setPrice(900);
                offer.setSecurityDeposit(700);
            };
            rents(what, offer);
            assertEquals(380, balance(stranger));
            assertEquals(100, balance(owner));
            SeRent rent = what != null ? area.getRent() : region.getRent();
            assertEquals(stranger.getUniqueId(), rent.getRenterId());
            assertEquals(20, rent.getSecurityDeposit());
            assertEquals(100, rent.getPrice());
            region.setRent(offer());
            area.setRent(offer());

            // It is gone.
            if (what != null) {
                afterQuestion = () -> Homestead.SUBAREA_CACHE.remove(20L);
                assertEquals(List.of("commands.rent.13"), rents(what, offer()));
                Homestead.SUBAREA_CACHE.putOrUpdate(area);
            }
            afterQuestion = () -> Homestead.REGION_CACHE.remove(10L);
            assertEquals(List.of("commands.rent.13"), rents(what, offer()));
            assertEquals(380, balance(stranger));
            Homestead.REGION_CACHE.putOrUpdate(region);
            held = null;
        }
    }

    @Test
    void aRenterLeavesOnce() throws Exception {
        SeRent rent = rented(stranger);
        assertEquals(stranger.getUniqueId(), rent.clearAndGetRenter());
        assertFalse(rent.hasRenter());
        assertNull(rent.clearAndGetRenter());
        assertTrue(Modifier.isSynchronized(SeRent.class.getMethod("clearAndGetRenter").getModifiers()));
    }

    /** A rent that another thread ends after the first question. */
    private SeRent endsMeanwhile() {
        SeRent rent = Mockito.spy(rented(stranger));
        Mockito.when(rent.getSecurityDeposit()).thenAnswer(call -> {
            if (rent.clearAndGetRenter() != null) PlayerBank.depositIfDue(stranger, 20);
            return 20.0;
        });
        Mockito.when(rent.hasRenter()).thenAnswer(call -> {
            boolean seen = (boolean) call.callRealMethod();
            rent.getSecurityDeposit();
            return seen;
        });
        return rent;
    }

    @Test
    void theDepositComesBackOnce() {
        SubArea area = area();
        for (boolean meanwhile : new boolean[]{true, false}) {
            for (SubArea what : new SubArea[]{area, null}) {
                for (String how : List.of("time", "handleCancelRent", "handleEndRent")) {
                    balances.clear();
                    region.setRent(offer());
                    area.setRent(offer());
                    SeRent rent = meanwhile ? endsMeanwhile() : rented(stranger);
                    if (what != null) what.setRent(rent);
                    else region.setRent(rent);
                    try (MockedConstruction<RentConfigMenu> ignored = Mockito.mockConstruction(RentConfigMenu.class)) {
                        if (how.equals("time")) RegionRent.trigger();
                        else click(RentConfigMenu.class, how, owner, region, what);
                    }
                    assertEquals(20, balance(stranger), how + " " + meanwhile + " " + what);
                    assertFalse(rent.hasRenter());
                }
            }
        }
    }

    // ---- wars ----

    @Test
    void aPrizeIsWhatTheLoserHas() {
        War war = new War(50, "w", "w", "", List.of(12L), 100, 1, null, 0, 0, 0, 0);
        for (int bank : new int[]{30, 300}) {
            region.setBank(bank);
            neighbour.setBank(1);
            WarManager.payPrize(war, region, neighbour);
            assertEquals(1 + Math.min(bank, 100), neighbour.getBank());
            assertEquals(Math.max(0, bank - 100), region.getBank());
        }
        war.setPrize(0);
        WarManager.payPrize(war, region, neighbour);
        assertEquals(200, region.getBank());

        // The winner is being deleted.
        war.setPrize(100);
        neighbour.closeBank();
        WarManager.payPrize(war, region, neighbour);
        assertEquals(200, region.getBank());
        assertEquals(0, neighbour.getBank());
        assertEquals(0, balance(owner));
    }

    @Test
    void aPrizeOfTwoDeletedRegionsGoesToTheOwner() {
        War war = new War(50, "w", "w", "", List.of(12L), 100, 1, null, 0, 0, 0, 0);
        region.setBank(300);
        neighbour.closeBank();
        Region loser = Mockito.spy(region);
        Mockito.doAnswer(call -> {
            double taken = (double) call.callRealMethod();
            if (taken == 100) loser.closeBank();
            return taken;
        }).when(loser).takeFromBank(Mockito.anyDouble());
        WarManager.payPrize(war, loser, neighbour);
        assertEquals(100, balance(owner));
    }

    @Test
    void aDeathPaysThePrizeTheSameWay() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        region.setBank(300);
        neighbour.closeBank();
        Homestead.WAR_CACHE.putOrUpdate(new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0));
        PlayerDeathEvent event = Mockito.mock(PlayerDeathEvent.class);
        Mockito.when(event.getEntity()).thenReturn(owner);
        new PlayerDeathListener().onPlayerDeath(event);
        assertNull(WarManager.findWar(50));
        assertTrue(said.contains("common.war_player_winner"));
        assertEquals(300, region.getBank());
        assertEquals(0, neighbour.getBank());
        assertTrue(RegionManager.findRegion(10) == region);
    }

    @Test
    void aRegionLeavesAWarOnce() {
        War war = Mockito.spy(new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0));
        Homestead.WAR_CACHE.putOrUpdate(war);
        Homestead.WAR_CACHE = Mockito.spy(Homestead.WAR_CACHE);
        assertSame(war, WarManager.removeRegionFromWar(10));
        Mockito.verify(Homestead.WAR_CACHE, Mockito.description("stored")).update(war);
        assertEquals(List.of(12L), war.getRegionIds());
        assertFalse(war.tryRemoveRegionId(10));
        // Another thread still saw it there.
        Mockito.when(war.getRegionIds()).thenReturn(List.of(10L, 12L));
        assertNull(WarManager.removeRegionFromWar(10));
    }

    private PlayerDeathEvent die() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        PlayerDeathEvent event = Mockito.mock(PlayerDeathEvent.class);
        Mockito.when(event.getEntity()).thenReturn(owner);
        new PlayerDeathListener().onPlayerDeath(event);
        return event;
    }

    @Test
    void aWarWithoutAPrizeHasNoneToWin() {
        Homestead.WAR_CACHE.putOrUpdate(new War(50, "w", "w", "", List.of(10L, 12L), 0, 1, null, 0, 0, 0, 0));
        die();
        assertNull(WarManager.findWar(50));
        assertFalse(said.contains("common.war_player_winner"));
    }

    @Test
    void aWarThatAnotherDeathEndedIsNotEndedAgain() {
        War war = Mockito.spy(new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0));
        Homestead.WAR_CACHE.putOrUpdate(war);
        Mockito.doReturn(false).when(war).tryRemoveRegionId(10);
        region.setBank(300);
        PlayerDeathEvent event = die();
        Mockito.verify(event, Mockito.never()).setKeepInventory(Mockito.anyBoolean());
        assertEquals(300, region.getBank());
        assertFalse(said.contains("common.war_player_death"));
    }

    // ---- a payment that is refused ----

    private static double owed(Player player) {
        return OwedMoney.get(player.getUniqueId());
    }

    private static File owedFile() {
        return new File(Homestead.getInstance().getDataFolder(), "owed.yml");
    }

    /** As after a restart. */
    private static void forgetOwed() throws ReflectiveOperationException {
        java.lang.reflect.Field field = OwedMoney.class.getDeclaredField("owed");
        field.setAccessible(true);
        field.set(null, null);
    }

    @Test
    void aDepositSaysWhetherItWasPaid() {
        assertTrue(PlayerBank.depositIfDue(owner, 5));
        assertTrue(PlayerBank.depositIfDue(owner, 0));
        assertFalse(PlayerBank.depositIfDue(null, 5));
        assertFalse(PlayerBank.withdrawIfDue(null, 5));
        assertFalse(PlayerBank.depositIfDue(owner, Double.NaN));
        assertFalse(PlayerBank.depositIfDue(owner, Double.POSITIVE_INFINITY));
        for (String does : List.of("refuse", "throw")) {
            economyDoes = does;
            assertFalse(PlayerBank.depositIfDue(owner, 5));
        }
        economyDoes = null;
        Mockito.doThrow(new IllegalStateException("test")).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());
        assertFalse(PlayerBank.withdrawIfDue(owner, 5));
        Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(false);
        assertFalse(PlayerBank.depositIfDue(owner, 5));
        assertEquals(5, balance(owner));
    }

    @Test
    void malformedDebtsStayOnDiskWithoutBlockingValidPayments() throws Exception {
        var file = new org.bukkit.configuration.file.YamlConfiguration();
        file.set("invalid", 1.0);
        file.set("1-1-1-1-1", 2.0);
        file.set(friend.getUniqueId().toString(), "unknown");
        file.set(owner.getUniqueId().toString(), 3.0);
        file.save(owedFile());
        forgetOwed();

        OwedMoney.payAll();
        forgetOwed();
        OwedMoney.payAll();

        assertEquals(3.0, balance(owner));
        file.load(owedFile());
        assertEquals(1.0, file.getDouble("invalid"));
        assertEquals(2.0, file.getDouble("1-1-1-1-1"));
        assertEquals("unknown", file.getString(friend.getUniqueId().toString()));
        assertFalse(file.contains(owner.getUniqueId().toString()));
    }

    @Test
    void whatCannotBePaidIsKeptAndPaidOnce() throws Exception {
        economyDoes = "throw";
        OwedMoney.pay(owner.getUniqueId(), 30);
        OwedMoney.pay(owner.getUniqueId(), 12.5);
        for (double nothing : new double[]{0, -4, Double.NaN, Double.POSITIVE_INFINITY}) OwedMoney.pay(owner.getUniqueId(), nothing);
        OwedMoney.pay(null, 30);
        UUID unknown = new UUID(5, 5);
        OwedMoney.pay(unknown, 7);
        assertEquals(42.5, owed(owner));
        assertFalse(new File(owedFile().getPath() + ".new").exists());

        // After a restart.
        forgetOwed();
        assertEquals(42.5, owed(owner));
        OwedMoney.payAll();
        assertEquals(42.5, owed(owner), "still refused");
        economyDoes = null;
        Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(false);
        OwedMoney.payAll();
        assertEquals(42.5, owed(owner));
        Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(true);
        OwedMoney.payAll();
        OwedMoney.payAll();
        assertEquals(42.5, balance(owner));
        assertEquals(0, owed(owner));
        assertEquals(7, OwedMoney.get(unknown));
        forgetOwed();
        assertEquals(0, owed(owner));
        assertEquals(7, OwedMoney.get(unknown));

        // A payment must not be paid again when it was not written down that it was paid.
        economyDoes = "refuse";
        OwedMoney.pay(owner.getUniqueId(), 3);
        Mockito.doAnswer(call -> {
            org.bukkit.configuration.file.YamlConfiguration file = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(owedFile());
            assertFalse(file.contains(owner.getUniqueId().toString()));
            return true;
        }).when(economy).deposit(Mockito.any(), Mockito.anyDouble());
        OwedMoney.payAll();

        // Nor when that cannot be written down.
        Mockito.doAnswer(call -> fail("paid")).when(economy).deposit(Mockito.any(), Mockito.anyDouble());
        File folder = new File(owedFile().getPath() + ".new");
        assertTrue(folder.mkdir());
        java.lang.reflect.Field kept = OwedMoney.class.getDeclaredField("owed");
        kept.setAccessible(true);
        ((org.bukkit.configuration.file.YamlConfiguration) kept.get(null)).set(owner.getUniqueId().toString(), 3.0);
        OwedMoney.payAll();
        assertEquals(3, owed(owner));
        assertTrue(folder.delete());

        // An unreadable file stays, also when it cannot be moved.
        java.nio.file.Files.writeString(owedFile().toPath(), "a: [");
        forgetOwed();
        assertTrue(owedFile().getParentFile().setWritable(false));
        try {
            for (int i = 0; i < 2; i++) assertThrows(IllegalStateException.class, () -> OwedMoney.pay(unknown, 4));
        } finally {
            assertTrue(owedFile().getParentFile().setWritable(true));
        }
        assertEquals("a: [", java.nio.file.Files.readString(owedFile().toPath()));
        forgetOwed();
        assertEquals(0, owed(owner));
        File[] aside = owedFile().getParentFile().listFiles((parent, name) -> name.startsWith("owed.yml.unreadable-"));
        assertEquals(1, aside.length);
        assertEquals("a: [", java.nio.file.Files.readString(aside[0].toPath()));
        aside[0].deleteOnExit();
    }

    @Test
    void refundsAndPricesAreOwed() {
        for (String does : List.of("refuse", "throw")) {
            economyDoes = does;
            double before = owed(owner);
            Mockito.when(config.getChunkPrice()).thenReturn(5.0);
            for (Runnable unclaim : List.<Runnable>of(this::unclaims, this::unclaimsInMenu)) {
                if (!ChunkManager.isChunkClaimed(chunk(OWN))) assertNull(ChunkManager.claimChunk(region, chunk(OWN)));
                unclaim.run();
                before += 5;
                assertEquals(before, owed(owner));
            }
            assertNull(ChunkManager.claimChunk(region, chunk(OWN)));

            // A rent.
            SubArea area = area();
            region.setRent(offer());
            area.setRent(offer());
            for (SubArea what : new SubArea[]{area, null}) {
                has(stranger, 500);
                rents(what, offer());
                before += 100;
                assertEquals(before, owed(owner));
                assertEquals(380, balance(stranger));
            }

            // The deposit of a rent.
            double renter = owed(stranger);
            assertTrue(area.endRent());
            assertTrue(region.endRent());
            assertFalse(area.endRent() || region.endRent());
            assertEquals(renter + 40, owed(stranger));

            // A sale.
            buys(stranger, sellSign());
            before += 100;
            assertEquals(before, owed(owner));
            assertTrue(region.isOwner(stranger));
            assertEquals(280, balance(stranger));
            region.setOwner(owner);

            // The region was deleted while the player paid.
            has(owner, 50);
            Mockito.doAnswer(call -> {
                region.closeBank();
                return pay(call.getArgument(0), -call.getArgument(1, Double.class));
            }).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());
            new DepositBankSubCmd().onExecution(owner, new String[]{"40"});
            assertEquals(before + 40, owed(owner), said.toString());
            assertEquals(10, balance(owner));
            Mockito.doAnswer(call -> pay(call.getArgument(0), -call.getArgument(1, Double.class))).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());
            region.reopenBank(0);
        }
    }

    @Test
    void aRefusedWithdrawalStaysInTheBank() {
        for (String does : List.of("refuse", "throw")) {
            economyDoes = does;
            said.clear();
            region.setBank(100);
            new WithdrawBankSubCmd().onExecution(owner, new String[]{"40"});
            assertEquals(List.of("commands.withdraw.9"), said);
            assertEquals(100, region.getBank());
            assertEquals(0, owed(owner));
        }
        // Deleted meanwhile.
        Mockito.doAnswer(call -> {
            region.closeBank();
            return false;
        }).when(economy).deposit(Mockito.any(), Mockito.anyDouble());
        new WithdrawBankSubCmd().onExecution(owner, new String[]{"40"});
        assertEquals(40, owed(owner));
        region.reopenBank(0);
        region.setBank(100);
        Mockito.doReturn(true).when(economy).deposit(Mockito.any(), Mockito.anyDouble());
        said.clear();
        new WithdrawBankSubCmd().onExecution(owner, new String[]{"40"});
        assertEquals(List.of("commands.withdraw.8"), said);
        assertEquals(60, region.getBank());
    }

    @Test
    void aRegionInAWarIsNotDeleted() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        War war = new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0);
        Homestead.WAR_CACHE.putOrUpdate(war);
        region.setBank(300);
        for (boolean menu : new boolean[]{false, true}) {
            deletes(menu);
            assertTrue(said.contains("commands.delete.5"), said.toString());
            assertFalse(said.contains("commands.delete.3"));
            assertSame(region, RegionManager.findRegion(10));
            assertEquals(300, region.getBank());
            assertEquals(0, balance(owner));
            assertSame(war, WarManager.findWarByRegion(10));
        }
    }

    @Test
    void aRegionInAWarIsNotMerged() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        War war = new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0);
        Homestead.WAR_CACHE.putOrUpdate(war);
        region.setBank(300);
        // Into another region of the same owner, and the other way round.
        assertEquals("commands.mergeaccept.6", RegionManager.tryToMerge(region, second, owner.getUniqueId()));
        assertEquals("commands.mergeaccept.6", RegionManager.tryToMerge(second, region, owner.getUniqueId()));
        assertSame(region, RegionManager.findRegion(10));
        assertSame(second, RegionManager.findRegion(11));
        assertEquals(300, region.getBank());
        assertFalse(region.isBankClosed());
        assertEquals(10, ChunkManager.findChunk(region.getUniqueId() + 100).getRegionId());
        assertSame(war, WarManager.findWarByRegion(10));
    }

    @Test
    void aMergeWithARegionInAWarIsNotRequested() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        Homestead.WAR_CACHE.putOrUpdate(new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0));
        for (Player player : List.of(owner, stranger)) {
            Mockito.when(player.isOnline()).thenReturn(true);
            Mockito.when(player.getPlayer()).thenReturn(player);
        }
        try {
            // From the region in the war, and into it.
            for (List<Region> pair : List.of(List.of(region, second), List.of(second, neighbour))) {
                said.clear();
                TargetRegionSession.newSession(owner, pair.get(0));
                new me.tayebyassine.homestead.commands.standard.subcommands.MergeRegionSubCmd()
                        .onExecution(owner, new String[]{pair.get(1).getName()});
                assertEquals(List.of("commands.mergeaccept.6"), said);
                assertFalse(me.tayebyassine.homestead.sessions.MergeRegionRequest.isFromHaveRequest(pair.get(0)));
            }
        } finally {
            me.tayebyassine.homestead.sessions.MergeRegionRequest.REQUESTS.clear();
        }
    }

    @Test
    void theLandOfARegionInAWarWaitsOnePeriodAtMost() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        Mockito.when(config.getUpkeepTimer()).thenReturn(3600);
        // A war that nobody ends.
        War war = new War(50, "w", "w", "", List.of(10L, 12L), 100, 1, null, 0, 0, 0, 0);
        Homestead.WAR_CACHE.putOrUpdate(war);
        second.setUpkeepAt(Long.MAX_VALUE);
        neighbour.setUpkeepAt(Long.MAX_VALUE);
        long due = System.currentTimeMillis() - 1000;
        region.setUpkeepAt(due);
        Mockito.when(owner.isOnline()).thenReturn(true);
        messages.when(() -> Messages.send(Mockito.any(Player.class), Mockito.anyString(), Mockito.any(Placeholder.class)))
                .thenAnswer(call -> said.add(call.getArgument(1)));
        said.clear();
        try (MockedStatic<me.tayebyassine.homestead.util.minecraft.economy.UpkeepUtility> upkeep =
                     Mockito.mockStatic(me.tayebyassine.homestead.util.minecraft.economy.UpkeepUtility.class)) {
            upkeep.when(() -> me.tayebyassine.homestead.util.minecraft.economy.UpkeepUtility.getAmountToPay(Mockito.any()))
                    .thenReturn(60d);
            upkeep.when(() -> me.tayebyassine.homestead.util.minecraft.economy.UpkeepUtility.getChunksToRemove(Mockito.any()))
                    .thenReturn(1);
            upkeep.when(me.tayebyassine.homestead.util.minecraft.economy.UpkeepUtility::getNewUpkeepAt)
                    .thenReturn(Long.MAX_VALUE);
            try (MockedStatic<ChunkManager> chunks = Mockito.mockStatic(ChunkManager.class, Mockito.CALLS_REAL_METHODS)) {
                chunks.when(() -> ChunkManager.removeRandomChunk(Mockito.anyLong())).thenAnswer(call -> null);
                // Too poor to pay: no land is taken while it fights, the upkeep stays due.
                region.setBank(30);
                me.tayebyassine.homestead.events.RegionUpkeep.trigger();
                assertEquals(30, region.getBank());
                assertEquals(due, region.getUpkeepAt());
                chunks.verify(() -> ChunkManager.removeRandomChunk(10L), Mockito.never());
                // The owner is told, once.
                assertEquals(List.of("common.upkeep_error_cannot_pay"), said);
                // A period after the due date the war no longer helps, a new war neither.
                region.setUpkeepAt(System.currentTimeMillis() - 3_600_000);
                Homestead.WAR_CACHE.remove(war.getUniqueId());
                Homestead.WAR_CACHE.putOrUpdate(new War(51, "v", "v", "", List.of(10L, 12L), 100, System.currentTimeMillis(), null, 0, 0, 0, 0));
                me.tayebyassine.homestead.events.RegionUpkeep.trigger();
                chunks.verify(() -> ChunkManager.removeRandomChunk(10L));
            }
            // Rich enough: the bank pays as usual, also during a war.
            region.setUpkeepAt(due);
            region.setBank(100);
            me.tayebyassine.homestead.events.RegionUpkeep.trigger();
            me.tayebyassine.homestead.events.RegionUpkeep.trigger();
            assertEquals(40, region.getBank());
            assertEquals(Long.MAX_VALUE, region.getUpkeepAt());
        }
    }

    @Test
    void aRegionInAWarTakesDepositsButPaysNothingOut() {
        Mockito.when(config.isWarsEnabled()).thenReturn(true);
        Homestead.WAR_CACHE.putOrUpdate(new War(50, "w", "w", "", List.of(10L, 12L), 100, System.currentTimeMillis(), null, 0, 0, 0, 0));
        has(owner, 100);
        said.clear();
        new DepositBankSubCmd().onExecution(owner, new String[]{"40"});
        assertFalse(said.contains("commands.deposit.3"), said.toString());
        assertEquals(40, region.getBank());
        assertEquals(60, balance(owner));
        said.clear();
        new WithdrawBankSubCmd().onExecution(owner, new String[]{"40"});
        assertEquals(List.of("commands.withdraw.3"), said);
        assertEquals(40, region.getBank());
        assertEquals(60, balance(owner));
    }

    @Test
    void anEarlyTimeOutCheckWaitsForTheDatabaseToo() {
        long now = System.currentTimeMillis();
        War war = Mockito.spy(new War(52, "o", "o", "", List.of(10L, 12L), 0, now, War.WagerType.OWNERSHIP, 5, 0, 0, now + 5000));
        Homestead.WAR_CACHE.putOrUpdate(war);
        List<Runnable> tasks = new ArrayList<>();
        Mockito.doAnswer(call -> {
            tasks.add(call.getArgument(0));
            return null;
        }).when(Homestead.getInstance()).runSyncTaskLater(Mockito.any(), Mockito.anyInt());
        WarManager.scheduleTimeout(war);
        assertEquals(1, tasks.size());
        // Woken a moment before the time-out, which has passed by the next look, while the database takes no changes.
        Mockito.when(war.hasTimedOut()).thenReturn(false, true);
        Mockito.when(war.getTimeout()).thenReturn(now - 1);
        Mockito.when(Homestead.getInstance().isEnabled()).thenReturn(false);
        tasks.get(0).run();
        assertSame(war, WarManager.findWar(52));
        assertEquals(2, tasks.size());
        tasks.get(1).run();
        assertSame(war, WarManager.findWar(52));
        assertEquals(3, tasks.size());
    }

    @Test
    void aFarTimeOutIsNotCheckedTooEarly() {
        long now = System.currentTimeMillis();
        War war = new War(51, "o", "o", "", List.of(10L, 12L), 0, now, War.WagerType.OWNERSHIP, 5, 0, 0,
                now + Integer.MAX_VALUE * 60_000L);
        Homestead.WAR_CACHE.putOrUpdate(war);
        List<Runnable> tasks = new ArrayList<>();
        List<Integer> seconds = new ArrayList<>();
        Mockito.doAnswer(call -> {
            tasks.add(call.getArgument(0));
            seconds.add(call.getArgument(1));
            return null;
        }).when(Homestead.getInstance()).runSyncTaskLater(Mockito.any(), Mockito.anyInt());
        WarManager.scheduleTimeout(war);
        assertEquals(List.of(Integer.MAX_VALUE), seconds);
        // Woken before the time-out: the war goes on and waits again.
        tasks.getFirst().run();
        assertEquals(2, seconds.size());
        assertTrue(seconds.get(1) > 1, seconds.toString());
        assertSame(war, WarManager.findWar(51));
    }

    // ---- rent offers ----

    private static SeRent rentOf(Region region, SubArea area) {
        return area != null ? area.getRent() : region.getRent();
    }

    @Test
    void theDepositThatComesBackIsTheOnePaid() {
        SubArea area = area();
        for (SubArea what : new SubArea[]{area, null}) {
            for (String how : List.of("time", "handleCancelRent", "handleEndRent")) {
                balances.clear();
                region.setRent(offer());
                area.setRent(offer());
                SeRent paid = rented(stranger);
                // Raised behind the renter's back, and kept through a save.
                paid.setSecurityDeposit(500);
                SeRent rent = SeRent.deserialize(paid.serialize());
                assertEquals(paid, rent);
                if (what != null) what.setRent(rent);
                else region.setRent(rent);
                try (MockedConstruction<RentConfigMenu> ignored = Mockito.mockConstruction(RentConfigMenu.class)) {
                    if (how.equals("time")) RegionRent.trigger();
                    else click(RentConfigMenu.class, how, owner, region, what);
                }
                assertEquals(20, balance(stranger), how + " " + what);
                assertFalse(rent.hasRenter());
                assertEquals(0, rent.getPaidDeposit());
                // The next renter is asked the new deposit.
                assertEquals(500, rent.getSecurityDeposit());
            }
        }
    }

    @Test
    void aRentOfAnOlderSaveGivesBackTheDepositItHas() {
        String old = stranger.getUniqueId() + ",60000,1,2,20.0,100.0,null";
        SeRent rent = SeRent.deserialize(old);
        assertEquals(20, rent.getPaidDeposit());
        assertEquals(old + ",20.0", rent.serialize());
        // Without a renter nobody paid anything.
        assertEquals(0, SeRent.deserialize("null,60000,0,-1,20.0,100.0,null,7.0").getPaidDeposit());
        assertEquals(0, offer().getPaidDeposit());
        // A paid deposit that is no amount is not paid out.
        for (String paid : List.of("NaN", "Infinity", "-Infinity", "-5.0")) {
            assertEquals(20, SeRent.deserialize(old + "," + paid).getPaidDeposit(), paid);
        }
    }

    @Test
    void theOfferOfARentThatSomebodyHoldsStays() {
        SubArea area = area();
        for (SubArea what : new SubArea[]{area, null}) {
            region.setRent(offer());
            area.setRent(offer());
            SeRent rent = rented(stranger);
            if (what != null) what.setRent(rent);
            else region.setRent(rent);
            for (String handler : List.of("handlePrice", "handleSecurityDeposit", "handleDuration")) {
                said.clear();
                click(RentConfigMenu.class, handler, owner, region, what, new Placeholder());
                assertEquals(List.of("commands.rent.16"), said, handler);
                assertFalse(PlayerInputSession.SESSIONS.containsKey(owner.getUniqueId()), handler);
            }
            assertEquals(20, rent.getSecurityDeposit());
            assertEquals(100, rent.getPrice());
            assertEquals(60_000, rent.getDuration());
            assertEquals(2, rent.getUntilAt());
        }
    }

    @Test
    void theOfferIsCheckedAtTheAnswer() {
        Mockito.when(Resources.<ConfigFile>get(ResourceType.Config).getPlayerInputType()).thenReturn("none");
        Mockito.when(config.getMaxRentPrice()).thenReturn(1000d);
        Mockito.when(config.getMaxSecurityDeposit()).thenReturn(1000d);
        Mockito.when(config.getMaxRentDays()).thenReturn(1000);
        SubArea area = area();
        try (MockedConstruction<RentConfigMenu> ignored = Mockito.mockConstruction(RentConfigMenu.class)) {
            for (SubArea what : new SubArea[]{area, null}) {
                for (String handler : List.of("handlePrice", "handleSecurityDeposit", "handleDuration")) {
                    for (String answer : List.of("NaN", "Infinity", "-Infinity", "1e999", "rented")) {
                        region.setRent(offer());
                        area.setRent(offer());
                        PlayerInputSession.SESSIONS.clear();
                        click(RentConfigMenu.class, handler, owner, region, what, new Placeholder());
                        PlayerInputSession session = PlayerInputSession.SESSIONS.get(owner.getUniqueId());
                        assertNotNull(session, handler);
                        said.clear();
                        boolean rented = answer.equals("rented");
                        // Somebody rents it while the owner types.
                        if (rented) assertTrue(what != null ? area.startRent(rented(visitor)) : region.startRent(rented(visitor)));
                        session.onChat(new AsyncPlayerChatEvent(false, owner, rented ? "50" : answer, new HashSet<>()));
                        SeRent rent = rentOf(region, what);
                        assertEquals(20, rent.getSecurityDeposit(), handler + " " + answer);
                        assertEquals(100, rent.getPrice(), handler + " " + answer);
                        assertEquals(60_000, rent.getDuration(), handler + " " + answer);
                        assertEquals(List.of(rented ? "commands.rent.16" : "commands.rent.10"), said, handler + " " + answer);
                    }
                }
            }
        } finally {
            PlayerInputSession.SESSIONS.clear();
        }
    }

    private void deletes(boolean menu) {
        said.clear();
        TargetRegionSession.newSession(owner, region);
        if (!menu) {
            new DeleteRegionSubCmd().onExecution(owner, new String[]{"confirm"});
            return;
        }
        InventoryClickEvent event = Mockito.mock(InventoryClickEvent.class);
        Mockito.when(event.isRightClick()).thenReturn(true);
        Mockito.when(event.isShiftClick()).thenReturn(true);
        try (MockedConstruction<AllRegionsMenu> ignored = Mockito.mockConstruction(AllRegionsMenu.class)) {
            Method method = MiscellaneousSettingsMenu.class.getDeclaredMethod("handleDeleteRegion", Player.class, Region.class);
            method.setAccessible(true);
            @SuppressWarnings("unchecked")
            BiConsumer<Player, InventoryClickEvent> click = (BiConsumer<Player, InventoryClickEvent>) method.invoke(null, owner, region);
            click.accept(owner, event);
            click.accept(owner, event);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aRegionWhoseMoneyIsRefusedStays() {
        for (boolean menu : new boolean[]{false, true}) {
            Homestead.REGION_CACHE.putOrUpdate(region);
            region.reopenBank(0);
            region.setBank(300);
            balances.clear();
            double before = owed(owner);
            for (String does : List.of("refuse", "throw")) {
                economyDoes = does;
                deletes(menu);
                assertEquals(List.of("commands.delete.4"), said);
                assertSame(region, RegionManager.findRegion(10));
                assertEquals(300, region.getBank());
                assertFalse(region.isBankClosed());
                assertTrue(region.addToBank(1, 1000));
                assertTrue(region.payFromBank(1));
                assertEquals(before, owed(owner));
            }
            economyDoes = null;

            // Sold after the deletion was allowed.
            onEvent(event -> region.setOwner(friend));
            deletes(menu);
            assertEquals(List.of("commands.delete.4"), said);
            assertSame(region, RegionManager.findRegion(10));
            assertEquals(300, region.getBank());
            onEvent(event -> { });
            region.setOwner(owner);

            // Without an economy the money waits.
            Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(false);
            deletes(menu);
            assertFalse(said.contains("commands.delete.4"));
            assertNull(RegionManager.findRegion(10));
            assertTrue(region.isBankClosed());
            assertEquals(before + 300, owed(owner));
            Mockito.when(Homestead.VAULT.isEconomyReady()).thenReturn(true);

            Homestead.REGION_CACHE.putOrUpdate(region);
            region.reopenBank(0);
            region.setBank(300);
            deletes(menu);
            assertNull(RegionManager.findRegion(10));
            assertEquals(300, balance(owner));
        }
    }

    @Test
    void theMoneyOfARegionDeletedDuringTheRefusalIsOwed() {
        region.setBank(300);
        Mockito.doAnswer(call -> {
            // The second click, which finds the bank empty.
            assertTrue(RegionManager.payBankToOwner(region, owner.getUniqueId()));
            RegionManager.deleteRegion(10);
            return false;
        }).when(economy).deposit(Mockito.any(), Mockito.anyDouble());
        RegionManager.payBankToOwner(region, owner.getUniqueId());
        assertEquals(300, owed(owner));
        assertEquals(0, region.getBank());
    }

    @Test
    void theMoneyOfAnUnknownOwnerWaits() {
        region.setBank(300);
        UUID id = owner.getUniqueId();
        Mockito.when(Homestead.getInstance().getOfflinePlayerSync(id)).thenReturn(null);
        assertTrue(RegionManager.payBankToOwner(region, id));
        assertEquals(300, owed(owner));
        assertTrue(region.isBankClosed());
    }

    @Test
    void aRegionThatIsDeletedIsNotSold() {
        Block sign = sellSign();
        has(stranger, 150);
        region.closeBank();
        buys(stranger, sign);
        assertEquals(List.of("signs.12"), said);
        assertEquals(150, balance(stranger));
        assertTrue(region.isOwner(owner));
    }

    @Test
    void aRenterWhomNobodyKnowsKeepsTheRentAndGetsTheDepositLater() {
        UUID unknown = new UUID(5, 5);
        SeRent rent = new SeRent(unknown, 60_000, 1, 2, 20, 100);
        assertEquals(rent, SeRent.deserialize(rent.serialize()));
        for (String how : List.of("time", "handleCancelRent", "handleEndRent")) {
            double before = OwedMoney.get(unknown);
            region.setRent(SeRent.deserialize(rent.serialize()));
            try (MockedConstruction<RentConfigMenu> ignored = Mockito.mockConstruction(RentConfigMenu.class)) {
                if (how.equals("time")) RegionRent.trigger();
                else click(RentConfigMenu.class, how, owner, region, null);
            }
            assertFalse(region.getRent().hasRenter(), how);
            assertEquals(before + 20, OwedMoney.get(unknown));
        }
    }

    @Test
    void aRentStartsOnlyWhenThereIsNone() throws Exception {
        SubArea area = area();
        for (SubArea what : new SubArea[]{area, null}) {
            region.setRent(offer());
            area.setRent(offer());
            held = what != null ? what : region;
            // Rented by another player between the question and the payment.
            afterQuestion = () -> assertTrue(what != null ? area.startRent(rented(visitor)) : region.startRent(rented(visitor)));
            has(stranger, 500);
            assertEquals(List.of("commands.rent.13"), rents(what, offer()));
            assertEquals(500, balance(stranger));
            assertEquals(visitor.getUniqueId(), (what != null ? area.getRent() : region.getRent()).getRenterId());
            assertTrue(Modifier.isSynchronized((what != null ? SubArea.class : Region.class).getMethod("startRent", SeRent.class).getModifiers()));

            // Set before the money is taken.
            region.setRent(offer());
            area.setRent(offer());
            Mockito.doAnswer(call -> {
                assertEquals(stranger.getUniqueId(), (what != null ? area.getRent() : region.getRent()).getRenterId());
                return false;
            }).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());
            SeRent offer = offer();
            assertEquals(List.of("signs.4"), rents(what, offer));
            assertFalse(region.getRent().hasRenter() || area.getRent().hasRenter());
            Mockito.doAnswer(call -> pay(call.getArgument(0), -call.getArgument(1, Double.class))).when(economy).withdraw(Mockito.any(), Mockito.anyDouble());
        }
    }
}
